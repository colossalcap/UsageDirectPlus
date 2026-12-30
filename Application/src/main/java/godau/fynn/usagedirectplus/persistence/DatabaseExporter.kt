package godau.fynn.usagedirectplus.persistence

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import godau.fynn.usagedirectplus.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.GZIPOutputStream

data class ExportResult(val filename: String, val uri: Uri, val mimeType: String, val bytesWritten: Long = 0L)

class ExportDirectoryMemory(private val prefs: SharedPreferences) {
    fun remember(uri: Uri) = prefs.edit().putString(PREF_MANUAL_EXPORT_URI, uri.toString()).apply()
    fun forget() = prefs.edit().remove(PREF_MANUAL_EXPORT_URI).apply()
    fun recall(): Uri? = (prefs.getString(PREF_MANUAL_EXPORT_URI, null)
        ?: prefs.getString(DatabaseExportWorker.PREF_EXPORT_URI, null))?.let(Uri::parse)

    companion object {
        const val PREF_MANUAL_EXPORT_URI = "manual_export_uri"
        @JvmStatic
        fun of(context: Context) = ExportDirectoryMemory(
            context.getSharedPreferences(HistoryDatabase.DATABASE_NAME, Context.MODE_PRIVATE)
        )
    }
}

object ShareExport {
    const val SHARE_MIME_TYPE = "application/octet-stream"

    @JvmStatic
    fun buildSendIntent(uri: Uri, filename: String): Intent = Intent(Intent.ACTION_SEND).apply {
        type = SHARE_MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, filename)
        putExtra(Intent.EXTRA_TITLE, filename)
        clipData = ClipData.newRawUri(filename, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @JvmStatic
    fun buildChooser(context: Context, uri: Uri, filename: String): Intent =
        Intent.createChooser(buildSendIntent(uri, filename), context.getString(R.string.export_share_chooser))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

object DatabaseExporter {
    private const val TAG = "DatabaseExporter"
    internal const val MIME_TYPE = "application/vnd.sqlite3"
    internal const val MIME_TYPE_GZ = "application/gzip"
    internal const val FIXED_FILENAME = "usageDirectPlus.sqlite3"
    internal const val FIXED_FILENAME_GZ = "usageDirectPlus.sqlite3.gz"
    private const val ALERT_CHANNEL_ID = "usagedirectplus_alerts"
    private const val ALERT_NOTIFICATION_ID = 4201

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    internal val TIMESTAMPED_PATTERN = Regex("^usageDirectPlus-.*\\.sqlite3(\\.gz)?$")

    @Throws(IOException::class)
    fun createVerifiedSnapshot(context: Context): File = synchronized(HistoryDatabase.EXPORT_LOCK) {
        val db = HistoryDatabase.get(context)
        val tempFile = File(context.cacheDir, "export_snapshot_${System.nanoTime()}.sqlite3")
        var created = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                if (tempFile.exists()) tempFile.delete()
                val escaped = tempFile.absolutePath.replace("'", "''")
                db.openHelper.writableDatabase.execSQL("VACUUM INTO '$escaped'")
                created = tempFile.exists() && tempFile.length() > 0
            } catch (e: Exception) {
                Log.w(TAG, "VACUUM INTO failed, falling back to WAL checkpoint + copy", e)
                tempFile.delete()
            }
        }
        if (!created) {
            db.checkpointWal()
            val dbFile = context.getDatabasePath(HistoryDatabase.DATABASE_NAME)
            if (!dbFile.exists() || dbFile.length() == 0L) throw IOException("Database file missing or empty")
            dbFile.copyTo(tempFile, overwrite = true)
        }
        try {
            verifySqliteFile(tempFile)
        } catch (e: Exception) {
            tempFile.delete()
            throw if (e is IOException) e else IOException("Snapshot verification failed", e)
        }
        tempFile
    }

    @Throws(IOException::class)
    internal fun verifySqliteFile(file: File) {
        if (!file.exists() || file.length() < SQLITE_MAGIC.size) {
            throw IOException("Snapshot missing or truncated (${file.length()} bytes)")
        }
        val header = ByteArray(SQLITE_MAGIC.size)
        FileInputStream(file).use { input ->
            if (input.read(header) != SQLITE_MAGIC.size || !header.contentEquals(SQLITE_MAGIC)) {
                throw IOException("Snapshot failed SQLite magic header check")
            }
        }
        var sqlite: SQLiteDatabase? = null
        try {
            sqlite = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            sqlite.rawQuery("PRAGMA quick_check", null).use { c ->
                val res = if (c.moveToFirst()) c.getString(0) else null
                if (!"ok".equals(res, ignoreCase = true)) throw IOException("PRAGMA quick_check failed: $res")
            }
        } catch (e: android.database.sqlite.SQLiteException) {
            throw IOException("SQLite verification failed: ${e.message}", e)
        } finally {
            sqlite?.close()
        }
    }

    @Throws(IOException::class)
    internal fun prepareExportPayload(context: Context, compress: Boolean): File {
        val snapshot = createVerifiedSnapshot(context)
        if (!compress) return snapshot
        val gzFile = File(context.cacheDir, "export_snapshot_${System.nanoTime()}.sqlite3.gz")
        try {
            FileInputStream(snapshot).use { input ->
                FileOutputStream(gzFile).use { rawOut ->
                    GZIPOutputStream(rawOut).use { gzOut ->
                        input.copyTo(gzOut, 8192)
                        gzOut.finish()
                        gzOut.flush()
                    }
                }
            }
            FileInputStream(gzFile).use { fis ->
                if (gzFile.length() < 2L || fis.read() != 0x1f || fis.read() != 0x8b) {
                    throw IOException("Compressed export failed GZIP header check")
                }
            }
            return gzFile
        } catch (e: Exception) {
            gzFile.delete()
            throw if (e is IOException) e else IOException("GZIP compression failed", e)
        } finally {
            snapshot.delete()
        }
    }

    @Throws(IOException::class)
    fun exportToDirectory(
        context: Context,
        directory: DocumentFile,
        compress: Boolean,
        useFixedFilename: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): ExportResult {
        val payload = prepareExportPayload(context, compress)
        val mime = if (compress) MIME_TYPE_GZ else MIME_TYPE
        try {
            if (useFixedFilename) return exportFixedAtomic(context, directory, payload, compress, mime)
            val filename = resolveUniqueTimestampedName(directory, compress, nowMs)
            val target = directory.createFile(mime, filename) ?: throw IOException("Could not create $filename")
            return try {
                val written = copyPayloadToDocument(context, payload, target, "w")
                ExportResult(target.name ?: filename, target.uri, mime, written)
            } catch (e: IOException) {
                target.delete()
                throw e
            }
        } finally {
            payload.delete()
        }
    }

    @Throws(IOException::class)
    private fun exportFixedAtomic(
        context: Context, directory: DocumentFile, payload: File, compress: Boolean, mime: String
    ): ExportResult {
        val fixedName = if (compress) FIXED_FILENAME_GZ else FIXED_FILENAME
        val staged = directory.createFile(mime, "usageDirectPlus_staging_${System.nanoTime()}.tmp")
            ?: throw IOException("Could not create staging file")
        val bytesWritten = try {
            copyPayloadToDocument(context, payload, staged, "w")
        } catch (e: IOException) {
            staged.delete()
            throw e
        }
        val existing = directory.findFile(fixedName)
        if (existing != null) {
            if (existing.renameTo("$fixedName.bak_${System.nanoTime()}")) {
                if (staged.renameTo(fixedName)) {
                    existing.delete()
                    return ExportResult(fixedName, staged.uri, mime, bytesWritten)
                }
                existing.renameTo(fixedName)
            }
            return try {
                val written = copyPayloadToDocument(context, payload, existing, "wt")
                staged.delete()
                ExportResult(fixedName, existing.uri, mime, written)
            } catch (e: IOException) {
                staged.delete()
                throw e
            }
        }
        if (staged.renameTo(fixedName)) return ExportResult(fixedName, staged.uri, mime, bytesWritten)
        val created = directory.createFile(mime, fixedName)
            ?: return ExportResult(staged.name ?: fixedName, staged.uri, mime, bytesWritten)
        return try {
            val written = copyPayloadToDocument(context, payload, created, "w")
            staged.delete()
            ExportResult(fixedName, created.uri, mime, written)
        } catch (e: IOException) {
            created.delete(); staged.delete(); throw e
        }
    }

    @Throws(IOException::class)
    private fun copyPayloadToDocument(context: Context, src: File, target: DocumentFile, mode: String): Long {
        val written = CRC32()
        val total = context.contentResolver.openOutputStream(target.uri, mode)?.use { out ->
            CheckedInputStream(FileInputStream(src), written).use { it.copyTo(out) }
        } ?: throw IOException("Could not open output stream for ${target.uri}")
        if (total <= 0L) throw IOException("Zero bytes written to ${target.uri}")

        // Read the file back, because older backups may be deleted once this one counts as saved
        val stored = CRC32()
        context.contentResolver.openInputStream(target.uri)?.use { input ->
            CheckedInputStream(input, stored).use {
                val buffer = ByteArray(8192)
                while (it.read(buffer) != -1) Unit
            }
        } ?: throw IOException("Could not read back ${target.uri}")
        if (stored.value != written.value) throw IOException("Saved file differs from the snapshot: ${target.uri}")
        return total
    }

    internal fun resolveUniqueTimestampedName(directory: DocumentFile, compress: Boolean, nowMs: Long = System.currentTimeMillis()): String {
        val ext = if (compress) "sqlite3.gz" else "sqlite3"
        val base = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date(nowMs))
        if (directory.findFile("usageDirectPlus-$base.$ext") == null) return "usageDirectPlus-$base.$ext"
        val ms = SimpleDateFormat("yyyy-MM-dd_HHmmss_SSS", Locale.US).format(Date(nowMs))
        if (directory.findFile("usageDirectPlus-$ms.$ext") == null) return "usageDirectPlus-$ms.$ext"
        for (i in 1..999) {
            val candidate = "usageDirectPlus-${ms}_$i.$ext"
            if (directory.findFile(candidate) == null) return candidate
        }
        return "usageDirectPlus-${ms}_${System.nanoTime()}.$ext"
    }

    internal fun removeOldExports(directory: DocumentFile, currentUri: Uri): Int {
        var deleted = 0
        for (file in directory.listFiles()) {
            val name = file.name ?: continue
            if (file.uri != currentUri && TIMESTAMPED_PATTERN.matches(name) && file.delete()) deleted++
        }
        return deleted
    }

    internal fun notifyHealthAlert(context: Context, title: String, message: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL_ID, context.getString(R.string.health_alert_channel_name), NotificationManager.IMPORTANCE_DEFAULT))
            nm.notify(
                ALERT_NOTIFICATION_ID,
                NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .build()
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post health notification", e)
        }
    }
}

class DatabaseExportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val prefs = ctx.getSharedPreferences(HistoryDatabase.DATABASE_NAME, Context.MODE_PRIVATE)
        val uriString = prefs.getString(PREF_EXPORT_URI, null)
        if (uriString.isNullOrBlank()) {
            prefs.edit().putString(PREF_LAST_EXPORT_STATUS, "Failed: No directory configured").apply()
            return@withContext Result.failure()
        }

        try { UsageSyncWorker.sync(ctx) } catch (e: Exception) { Log.w(TAG, "Pre-export sync failed", e) }

        val directory = try {
            directoryResolver(ctx, Uri.parse(uriString))
        } catch (_: SecurityException) {
            return@withContext failPerm(ctx, prefs, "Directory access revoked")
        }
        if (directory == null || !directory.exists() || !directory.canWrite()) {
            return@withContext failPerm(ctx, prefs, "Export directory not accessible")
        }

        val useFixed = prefs.getBoolean(PREF_EXPORT_FIXED_FILENAME, false)
        val compress = prefs.getBoolean(PREF_EXPORT_COMPRESS, false)
        val removeOld = prefs.getBoolean(PREF_EXPORT_REMOVE_OLD, false)

        return@withContext try {
            val res = DatabaseExporter.exportToDirectory(ctx, directory, compress, useFixed)
            if (removeOld && !useFixed) DatabaseExporter.removeOldExports(directory, res.uri)
            prefs.edit()
                .putLong(PREF_LAST_EXPORT_TIME, System.currentTimeMillis())
                .putString(PREF_LAST_EXPORT_STATUS, "OK")
                .putLong(PREF_LAST_EXPORT_BYTES, res.bytesWritten)
                .putInt(PREF_EXPORT_FAILURES, 0)
                .apply()
            Result.success()
        } catch (e: SecurityException) {
            failPerm(ctx, prefs, "Permission revoked: ${e.message}")
        } catch (e: IOException) {
            Log.e(TAG, "Transient IO error during export; retrying", e)
            val failures = prefs.getInt(PREF_EXPORT_FAILURES, 0) + 1
            prefs.edit()
                .putString(PREF_LAST_EXPORT_STATUS, "Retry ($failures): ${e.message ?: "IO error"}")
                .putInt(PREF_EXPORT_FAILURES, failures)
                .apply()
            if (failures >= 2) {
                DatabaseExporter.notifyHealthAlert(ctx, "UsageDirectPlus: Backup Retrying", "Export failed $failures times: ${e.message ?: "IO error"}")
            }
            Result.retry()
        }
    }

    private fun failPerm(ctx: Context, prefs: SharedPreferences, reason: String): Result {
        prefs.edit().putString(PREF_LAST_EXPORT_STATUS, "Failed: $reason").apply()
        DatabaseExporter.notifyHealthAlert(ctx, "UsageDirectPlus: Backup Failed", "$reason. Re-select the export folder.")
        return Result.failure()
    }

    companion object {
        private const val TAG = "DatabaseExportWorker"
        const val WORK_NAME = "database_export"
        const val PREF_EXPORT_ENABLED = "export_enabled"
        const val PREF_EXPORT_URI = "export_uri"
        const val PREF_EXPORT_INTERVAL_HOURS = "export_interval_hours"
        const val PREF_EXPORT_FIXED_FILENAME = "export_fixed_filename"
        const val PREF_EXPORT_REMOVE_OLD = "export_remove_old"
        const val PREF_EXPORT_COMPRESS = "export_compress"
        const val PREF_LAST_EXPORT_TIME = "last_export_time"
        const val PREF_LAST_EXPORT_STATUS = "last_export_status"
        const val PREF_LAST_EXPORT_BYTES = "last_export_bytes"
        const val PREF_EXPORT_FAILURES = "export_consecutive_failures"

        internal var directoryResolver: (Context, Uri) -> DocumentFile? = { ctx, uri ->
            if (uri.scheme == "file") uri.path?.let { DocumentFile.fromFile(File(it)) }
            else DocumentFile.fromTreeUri(ctx, uri)
        }

        @JvmStatic
        fun schedule(context: Context, intervalHours: Long) {
            val request = PeriodicWorkRequestBuilder<DatabaseExportWorker>(intervalHours, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        @JvmStatic
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
