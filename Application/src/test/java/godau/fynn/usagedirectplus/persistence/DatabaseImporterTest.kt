package godau.fynn.usagedirectplus.persistence

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class DatabaseImporterTest {

    private val zone = ZoneOffset.UTC
    private val oldDay = LocalDate.of(2026, 3, 1)
    private val sharedDay = LocalDate.of(2027, 6, 14)

    private lateinit var context: Context
    private lateinit var folder: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        folder = File(context.cacheDir, "backups_${System.nanoTime()}").apply { mkdirs() }
        openFreshDatabase()
    }

    @After
    fun tearDown() {
        HistoryDatabase.resetInstanceForTesting()
        context.deleteDatabase(HistoryDatabase.DATABASE_NAME)
        folder.deleteRecursively()
    }

    /** Stands in for a new phone or a reinstalled app. */
    private fun openFreshDatabase(): HistoryDatabase {
        HistoryDatabase.resetInstanceForTesting()
        context.deleteDatabase(HistoryDatabase.DATABASE_NAME)
        return Room.databaseBuilder(context, HistoryDatabase::class.java, HistoryDatabase.DATABASE_NAME)
            .allowMainThreadQueries().build().also(HistoryDatabase::setInstanceForTesting)
    }

    private fun at(day: LocalDate, hour: Int) = day.atTime(LocalTime.of(hour, 0)).toInstant(zone).toEpochMilli()

    private fun HistoryDatabase.record(day: LocalDate, fromHour: Int, toHour: Int, app: String) {
        getUsageIntervalDao().insertNonOverlapping(listOf(UsageInterval(at(day, fromHour), at(day, toHour), app)))
        getUsageStatsDao().replaceFromIntervals(
            day.toEpochDay(), getUsageIntervalDao().getByTimeRange(at(day, 0), at(day.plusDays(1), 0)), zone
        )
    }

    private fun HistoryDatabase.hoursOn(day: LocalDate) = getUsageStatsDao().getTotalTimeUsed(day.toEpochDay()) / 3_600_000L

    private fun export(compress: Boolean): Uri =
        DatabaseExporter.exportToDirectory(context, DocumentFile.fromFile(folder), compress).uri

    /** Off the main thread, as in the app. */
    private fun restore(uri: Uri): Int = runBlocking(Dispatchers.IO) { DatabaseImporter.restore(context, uri, zone) }

    @Test
    fun restoreAddsBackupToWhatIsAlreadyRecorded() {
        for (compress in listOf(false, true)) {
            val before = openFreshDatabase()
            before.record(oldDay, 9, 11, "com.old")
            before.record(sharedDay, 8, 10, "com.shared")
            // From a time when only daily totals were kept
            before.getUsageStatsDao().insert(listOf(SimpleUsageStat(100, 3_600_000L, "com.ancient", true)))
            before.getScreenEventDao().insert(listOf(ScreenEvent(at(oldDay, 9), ScreenEvent.KEYGUARD_HIDDEN)))
            before.getAppColorDao().insert(arrayOf(AppColor("com.old", 1, 2), AppColor("com.shared", 2, 1)))
            val backup = export(compress)

            val after = openFreshDatabase()
            after.record(sharedDay, 9, 13, "com.shared")
            after.getAppColorDao().insert(arrayOf(AppColor("com.shared", 9, 1)))

            assertThat(restore(backup)).isEqualTo(3)
            restore(backup) // a second run changes nothing

            assertThat(after.hoursOn(oldDay)).isEqualTo(2)
            assertThat(after.hoursOn(sharedDay)).isEqualTo(5)
            assertThat(after.getUsageIntervalDao().getCount()).isEqualTo(2)
            assertThat(after.getUsageStatsDao().getHiddenAmount()).isEqualTo(1)
            assertThat(after.getScreenEventDao().getCount()).isEqualTo(1)
            assertThat(after.getAppColorDao().getAppColorMap()).containsExactly("com.old", 1, "com.shared", 9)
        }
    }

    @Test
    fun unusableFileIsRejectedAndLeavesHistoryUntouched() {
        val db = openFreshDatabase()
        db.record(sharedDay, 9, 13, "com.shared")
        val text = File(folder, "notes.txt").apply { writeText("not a database, just some notes") }
        val otherApp = File(folder, "other.sqlite3")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(otherApp, null).use {
            it.execSQL("CREATE TABLE notes(id INTEGER)")
            it.version = 10
        }

        for (file in listOf(text, otherApp)) {
            assertThrows(IOException::class.java) { restore(Uri.fromFile(file)) }
        }

        assertThat(db.hoursOn(sharedDay)).isEqualTo(4)
        assertThat(context.cacheDir.list().orEmpty().filter { it.startsWith("restore_") }).isEmpty()
    }
}
