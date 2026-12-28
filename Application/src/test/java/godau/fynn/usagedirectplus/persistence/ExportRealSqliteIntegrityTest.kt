package godau.fynn.usagedirectplus.persistence

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPInputStream

@RunWith(RobolectricTestRunner::class)
class ExportRealSqliteIntegrityTest {

    private lateinit var context: Context
    private lateinit var exportDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HistoryDatabase.resetInstanceForTesting()
        deleteDbFiles()
        exportDir = File(System.getProperty("java.io.tmpdir"), "udp_exp_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        HistoryDatabase.resetInstanceForTesting()
        deleteDbFiles()
        exportDir.deleteRecursively()
    }

    private fun deleteDbFiles() {
        val base = context.getDatabasePath(HistoryDatabase.DATABASE_NAME)
        base.delete()
        File("${base.path}-wal").delete()
        File("${base.path}-shm").delete()
        File("${base.path}-journal").delete()
    }

    private fun seedRealWalDatabase(): HistoryDatabase {
        val db = Room.databaseBuilder(context, HistoryDatabase::class.java, HistoryDatabase.DATABASE_NAME)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()
        HistoryDatabase.setInstanceForTesting(db)

        db.getUsageIntervalDao().insertNonOverlapping(
            listOf(
                UsageInterval(100_000L, 160_000L, "com.alpha"),
                UsageInterval(200_000L, 380_000L, "com.beta")
            )
        )
        db.getUsageStatsDao().insert(
            listOf(
                SimpleUsageStat(20_820L, 60_000L, "com.alpha", false),
                SimpleUsageStat(20_820L, 180_000L, "com.beta", true)
            )
        )
        db.getScreenEventDao().insert(
            listOf(
                ScreenEvent(100_000L, ScreenEvent.SCREEN_ON),
                ScreenEvent(100_000L, ScreenEvent.KEYGUARD_HIDDEN),
                ScreenEvent(380_000L, ScreenEvent.SCREEN_OFF)
            )
        )
        db.getLastUsedDao().insert(mapOf("com.alpha" to 160_000L, "com.beta" to 380_000L))
        db.getAppColorDao().insert(arrayOf(AppColor("com.alpha", 0xFF112233.toInt(), 1)))
        return db
    }

    private fun assertExportedSqliteFileMatchesSeededData(sqliteFile: File) {
        val header = sqliteFile.inputStream().use { ByteArray(16).also { buf -> assertThat(it.read(buf)).isEqualTo(16) } }
        assertThat(header).isEqualTo("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))

        SQLiteDatabase.openDatabase(sqliteFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { ro ->
            ro.rawQuery("PRAGMA integrity_check", null).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("ok")
            }
            ro.rawQuery("SELECT COUNT(*) FROM usageIntervals", null).use { c ->
                c.moveToFirst(); assertThat(c.getLong(0)).isEqualTo(2L)
            }
            ro.rawQuery("SELECT COUNT(*) FROM usageStats", null).use { c ->
                c.moveToFirst(); assertThat(c.getLong(0)).isEqualTo(2L)
            }
            ro.rawQuery("SELECT COUNT(*) FROM screenEvents", null).use { c ->
                c.moveToFirst(); assertThat(c.getLong(0)).isEqualTo(3L)
            }
            ro.rawQuery(
                "SELECT a.applicationId, i.beginTime, i.endTime FROM usageIntervals i INNER JOIN apps a ON a.id = i.appId ORDER BY i.beginTime",
                null
            ).use { c ->
                val rows = mutableListOf<String>()
                while (c.moveToNext()) rows += "${c.getString(0)}:${c.getLong(1)}-${c.getLong(2)}"
                assertThat(rows).containsExactly("com.alpha:100000-160000", "com.beta:200000-380000").inOrder()
            }
        }
    }

    @Test
    fun uncompressedExport_validSqliteWithFreshWalData() {
        seedRealWalDatabase()
        val docDir = DocumentFile.fromFile(exportDir)

        val result = DatabaseExporter.exportToDirectory(context, docDir, compress = false, useFixedFilename = false)

        assertThat(result.filename).matches("usageDirectPlus-\\d{4}-\\d{2}-\\d{2}_\\d{6}\\.sqlite3")
        assertThat(result.mimeType).isEqualTo(DatabaseExporter.MIME_TYPE)
        assertThat(result.bytesWritten).isGreaterThan(0L)

        val exportedFile = File(exportDir, result.filename)
        assertThat(exportedFile.exists()).isTrue()
        assertExportedSqliteFileMatchesSeededData(exportedFile)
    }

    @Test
    fun compressedExport_gzipRoundTripValidSqlite() {
        seedRealWalDatabase()
        val docDir = DocumentFile.fromFile(exportDir)

        val result = DatabaseExporter.exportToDirectory(context, docDir, compress = true, useFixedFilename = false)

        assertThat(result.filename).endsWith(".sqlite3.gz")
        assertThat(result.mimeType).isEqualTo(DatabaseExporter.MIME_TYPE_GZ)
        val gzFile = File(exportDir, result.filename)
        assertThat(gzFile.exists()).isTrue()

        val rawBytes = gzFile.readBytes()
        assertThat(rawBytes[0]).isEqualTo(0x1f.toByte())
        assertThat(rawBytes[1]).isEqualTo(0x8b.toByte())

        val decompressed = File(exportDir, "decompressed.sqlite3")
        GZIPInputStream(gzFile.inputStream()).use { input ->
            decompressed.outputStream().use { output -> input.copyTo(output) }
        }
        assertExportedSqliteFileMatchesSeededData(decompressed)
    }

    @Test
    fun timestampCollision_distinctFilenamesSameSecond() {
        seedRealWalDatabase()
        val docDir = DocumentFile.fromFile(exportDir)
        val fixedNow = 1_800_000_000_123L

        val r1 = DatabaseExporter.exportToDirectory(context, docDir, compress = false, useFixedFilename = false, nowMs = fixedNow)
        val r2 = DatabaseExporter.exportToDirectory(context, docDir, compress = false, useFixedFilename = false, nowMs = fixedNow)
        val r3 = DatabaseExporter.exportToDirectory(context, docDir, compress = false, useFixedFilename = false, nowMs = fixedNow)

        assertThat(setOf(r1.filename, r2.filename, r3.filename)).hasSize(3)
        assertThat(File(exportDir, r1.filename).exists()).isTrue()
        assertThat(File(exportDir, r2.filename).exists()).isTrue()
        assertThat(File(exportDir, r3.filename).exists()).isTrue()
    }

    @Test
    fun fixedFilename_atomicSwapNoTempLeftovers() {
        val db = seedRealWalDatabase()
        val docDir = DocumentFile.fromFile(exportDir)

        val first = DatabaseExporter.exportToDirectory(context, docDir, compress = false, useFixedFilename = true)
        assertThat(first.filename).isEqualTo(DatabaseExporter.FIXED_FILENAME)

        // Add another row in WAL and re-export to same fixed filename
        db.getUsageIntervalDao().insertNonOverlapping(listOf(UsageInterval(500_000L, 600_000L, "com.gamma")))
        val second = DatabaseExporter.exportToDirectory(context, docDir, compress = false, useFixedFilename = true)

        assertThat(second.filename).isEqualTo(DatabaseExporter.FIXED_FILENAME)
        val files = exportDir.listFiles().orEmpty().map { it.name }
        assertThat(files).containsExactly(DatabaseExporter.FIXED_FILENAME)

        SQLiteDatabase.openDatabase(File(exportDir, DatabaseExporter.FIXED_FILENAME).absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { ro ->
            ro.rawQuery("SELECT COUNT(*) FROM usageIntervals", null).use { c ->
                c.moveToFirst(); assertThat(c.getLong(0)).isEqualTo(3L)
            }
        }
    }

    @Test
    fun fixedFilename_ioFailurePreservesExistingBackup() {
        seedRealWalDatabase()
        val existingBackup = File(exportDir, DatabaseExporter.FIXED_FILENAME)
        val sentinel = "ORIGINAL-GOOD-BACKUP-BYTES".toByteArray()
        existingBackup.writeBytes(sentinel)

        val stagedUri = Uri.parse("content://mock/staged.tmp")
        val stagedDoc = mockk<DocumentFile>(relaxed = true) {
            every { uri } returns stagedUri
        }
        val existingDoc = mockk<DocumentFile>(relaxed = true) {
            every { name } returns DatabaseExporter.FIXED_FILENAME
        }
        val mockDir = mockk<DocumentFile> {
            every { createFile(DatabaseExporter.MIME_TYPE, match { it.startsWith("usageDirectPlus_staging_") }) } returns stagedDoc
            every { findFile(DatabaseExporter.FIXED_FILENAME) } returns existingDoc
        }
        val failingResolver = mockk<ContentResolver> {
            every { openOutputStream(stagedUri, "w") } returns object : OutputStream() {
                private var count = 0
                override fun write(b: Int) {
                    if (++count > 32) throw IOException("Simulated disk full")
                }
            }
        }
        val mockCtx = mockk<Context> {
            every { applicationContext } returns context
            every { cacheDir } returns context.cacheDir
            every { getDatabasePath(any()) } answers { context.getDatabasePath(firstArg()) }
            every { contentResolver } returns failingResolver
        }

        var caught: IOException? = null
        try {
            DatabaseExporter.exportToDirectory(mockCtx, mockDir, compress = false, useFixedFilename = true)
        } catch (e: IOException) {
            caught = e
        }

        assertThat(caught).isNotNull()
        verify(exactly = 1) { stagedDoc.delete() }
        verify(exactly = 0) { existingDoc.renameTo(any()) }
        verify(exactly = 0) { existingDoc.delete() }
        assertThat(existingBackup.readBytes()).isEqualTo(sentinel)
    }

    @Test
    fun timestampedExport_deletesPartialOnIoFailure() {
        seedRealWalDatabase()
        val targetUri = Uri.parse("content://mock/broken.sqlite3")
        val targetDoc = mockk<DocumentFile>(relaxed = true) {
            every { uri } returns targetUri
            every { name } returns "usageDirectPlus-2027-01-01_000000.sqlite3"
        }
        val mockDir = mockk<DocumentFile> {
            every { findFile(any()) } returns null
            every { createFile(any(), any()) } returns targetDoc
        }
        val mockResolver = mockk<ContentResolver> {
            every { openOutputStream(targetUri, "w") } returns null
        }
        val mockCtx = mockk<Context> {
            every { applicationContext } returns context
            every { cacheDir } returns context.cacheDir
            every { getDatabasePath(any()) } answers { context.getDatabasePath(firstArg()) }
            every { contentResolver } returns mockResolver
        }

        var caught: IOException? = null
        try {
            DatabaseExporter.exportToDirectory(mockCtx, mockDir, compress = false, useFixedFilename = false)
        } catch (e: IOException) {
            caught = e
        }

        assertThat(caught).isNotNull()
        verify(exactly = 1) { targetDoc.delete() }
    }

    @Test
    fun verifySqliteFile_rejectsMissingEmptyAndCorrupt() {
        val missing = File(exportDir, "missing.sqlite3")
        assertThrowsIo { DatabaseExporter.verifySqliteFile(missing) }

        val truncated = File(exportDir, "trunc.sqlite3").apply { writeBytes(ByteArray(5)) }
        assertThrowsIo { DatabaseExporter.verifySqliteFile(truncated) }

        val badHeader = File(exportDir, "bad_header.sqlite3").apply { writeBytes("NOT A SQLITE DB!".toByteArray()) }
        assertThrowsIo { DatabaseExporter.verifySqliteFile(badHeader) }

        val corruptBody = File(exportDir, "corrupt_body.sqlite3").apply {
            val out = ByteArrayOutputStream()
            out.write("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))
            out.write(ByteArray(4096) { 0x5A })
            writeBytes(out.toByteArray())
        }
        assertThrowsIo { DatabaseExporter.verifySqliteFile(corruptBody) }
    }

    private fun assertThrowsIo(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IOException) {
            threw = true
        }
        assertThat(threw).isTrue()
    }
}
