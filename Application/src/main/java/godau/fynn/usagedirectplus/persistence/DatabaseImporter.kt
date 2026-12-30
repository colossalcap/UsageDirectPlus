package godau.fynn.usagedirectplus.persistence

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.room.Room
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.GZIPInputStream

/** Adds the history in an exported database to the current one. Nothing already recorded is removed. */
object DatabaseImporter {
    private const val TAG = "DatabaseImporter"

    /** Returns the number of days found in the backup. */
    @Throws(IOException::class)
    fun restore(context: Context, uri: Uri, zone: ZoneId = ZoneId.systemDefault()): Int {
        val copy = File(context.cacheDir, "restore_${System.nanoTime()}.sqlite3")
        try {
            val source = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open $uri")
            source.use { raw -> decompressed(raw.buffered()).use { input -> copy.outputStream().use { input.copyTo(it) } } }
            DatabaseExporter.verifySqliteFile(copy)

            // Opening the copy through Room upgrades backups made by older versions
            val backup = Room.databaseBuilder(context, HistoryDatabase::class.java, copy.absolutePath)
                .addMigrations(*HistoryDatabase.ALL_MIGRATIONS)
                .build()
            try {
                return merge(backup, HistoryDatabase.get(context), zone)
            } finally {
                backup.close()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Restore failed", e)
            throw IOException("Not a usable backup: ${e.message}", e)
        } finally {
            for (suffix in listOf("", "-wal", "-shm", "-journal")) File(copy.path + suffix).delete()
        }
    }

    private fun decompressed(input: BufferedInputStream) = input.run {
        mark(2)
        val isGzip = read() == 0x1f && read() == 0x8b
        reset()
        if (isGzip) GZIPInputStream(this) else this
    }

    private fun merge(from: HistoryDatabase, into: HistoryDatabase, zone: ZoneId): Int {
        val stats = from.getUsageStatsDao().getAllUsageStats()
        val intervals = from.getUsageIntervalDao().getByTimeRange(Long.MIN_VALUE, Long.MAX_VALUE)
        val screenEvents = from.getScreenEventDao().getByTimeRange(Long.MIN_VALUE, Long.MAX_VALUE)
        val lastUsed = from.getLastUsedDao().getLastUsedStats().associate { it.applicationId to it.lastUsed }
        val colors = from.getAppColorDao().getAppColors()

        into.runInTransaction {
            val statsDao = into.getUsageStatsDao()
            val intervalDao = into.getUsageIntervalDao()
            val before = statsDao.getAllUsageStats()
            intervalDao.insertNonOverlapping(intervals)
            into.getScreenEventDao().insert(screenEvents)
            into.getLastUsedDao().insert(lastUsed)
            val coloredApps = into.getAppColorDao().getAppColors().map { it.applicationId }.toSet()
            into.getAppColorDao().insert(colors.filter { it.applicationId !in coloredApps }.toTypedArray())

            // A day recorded partly in each database needs a new total. Days from before sessions
            // were stored have only a total, so the largest known value wins.
            val days = stats.map { it.day }.toSet()
            for (day in days) {
                val date = LocalDate.ofEpochDay(day)
                val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                statsDao.replaceFromIntervals(day, intervalDao.getByTimeRange(start, end), zone)
            }
            val merged = (before + stats + statsDao.getAllUsageStats())
                .filter { it.day in days }
                .groupBy { it.day to it.applicationId }
                .map { (key, rows) -> SimpleUsageStat(key.first, rows.maxOf { it.timeUsed }, key.second, rows.any { it.hidden }) }
            statsDao.insert(merged)
        }
        return stats.distinctBy { it.day }.size
    }
}
