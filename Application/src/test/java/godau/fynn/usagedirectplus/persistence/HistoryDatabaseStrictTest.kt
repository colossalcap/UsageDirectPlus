package godau.fynn.usagedirectplus.persistence

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class HistoryDatabaseStrictTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HistoryDatabase.resetInstanceForTesting()
        deleteDbFiles(HistoryDatabase.DATABASE_NAME)
        deleteDbFiles("mig-v1-to-v10")
        deleteDbFiles("mig-v6-to-v10")
        deleteDbFiles("mig-v9-to-v10")
        deleteDbFiles("wal-test-db")
        context.getSharedPreferences(HistoryDatabase.DATABASE_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        HistoryDatabase.resetInstanceForTesting()
        deleteDbFiles(HistoryDatabase.DATABASE_NAME)
        deleteDbFiles("mig-v1-to-v10")
        deleteDbFiles("mig-v6-to-v10")
        deleteDbFiles("mig-v9-to-v10")
        deleteDbFiles("wal-test-db")
    }

    private fun deleteDbFiles(name: String) {
        val base = context.getDatabasePath(name)
        base.delete()
        File("${base.path}-wal").delete()
        File("${base.path}-shm").delete()
        File("${base.path}-journal").delete()
    }

    private fun inMemoryDb(): HistoryDatabase =
        Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    // --- 1. Full Migration Chain (v1->v10, v6->v10, v9->v10) ---

    @Test
    fun migration1To10_convertsLegacyDatesAndPreservesAllHistory() {
        val dbName = "mig-v1-to-v10"
        createRawDatabase(dbName, 1) { db ->
            db.execSQL("CREATE TABLE `usageStats` (`day` INTEGER NOT NULL, `month` INTEGER NOT NULL, `year` INTEGER NOT NULL, `timeUsed` INTEGER NOT NULL, `applicationId` TEXT NOT NULL, PRIMARY KEY(`day`, `month`, `year`, `applicationId`))")
            // Legacy month is 0-indexed (0 = January)
            db.execSQL("INSERT INTO usageStats VALUES (15, 0, 2026, 123456, 'com.legacy.app')")
        }

        val migrated = Room.databaseBuilder(context, HistoryDatabase::class.java, dbName)
            .addMigrations(*HistoryDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val expectedDay = LocalDate.of(2026, 1, 15).toEpochDay()
            assertThat(migrated.getUsageStatsDao().getTotalTimeUsed(expectedDay)).isEqualTo(123_456L)
            val stats = migrated.getUsageStatsDao().getUsageStats()
            assertThat(stats).hasLength(1)
            assertThat(stats[0].applicationId).isEqualTo("com.legacy.app")
            assertThat(stats[0].hidden).isFalse()

            migrated.openHelper.writableDatabase.query("PRAGMA integrity_check").use { c ->
                c.moveToFirst()
                assertThat(c.getString(0)).isEqualTo("ok")
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migration6To10_normalizesAppsKeepsHiddenFlagsAndUpgradesScreenEventsPK() {
        val dbName = "mig-v6-to-v10"
        createRawDatabase(dbName, 6) { db ->
            db.execSQL("CREATE TABLE `usageStats` (`day` INTEGER NOT NULL, `timeUsed` INTEGER NOT NULL, `applicationId` TEXT NOT NULL, `hidden` INTEGER NOT NULL, PRIMARY KEY(`day`, `applicationId`))")
            db.execSQL("CREATE TABLE `lastUsed` (`applicationId` TEXT NOT NULL, `lastUsed` INTEGER NOT NULL, PRIMARY KEY(`applicationId`))")
            db.execSQL("CREATE TABLE `colors` (`applicationId` TEXT NOT NULL, `color` INTEGER NOT NULL, `priority` INTEGER NOT NULL, PRIMARY KEY(`applicationId`))")
            db.execSQL("CREATE TABLE `usageIntervals` (`beginTime` INTEGER NOT NULL, `endTime` INTEGER NOT NULL, `applicationId` TEXT NOT NULL, PRIMARY KEY(`beginTime`, `applicationId`))")
            db.execSQL("CREATE INDEX `index_usageIntervals_applicationId` ON `usageIntervals` (`applicationId`)")
            db.execSQL("CREATE INDEX `index_usageIntervals_beginTime` ON `usageIntervals` (`beginTime`)")
            db.execSQL("CREATE TABLE `screenEvents` (`timestamp` INTEGER NOT NULL, `eventType` INTEGER NOT NULL, PRIMARY KEY(`timestamp`))")
            db.execSQL("CREATE INDEX `index_screenEvents_timestamp` ON `screenEvents` (`timestamp`)")

            db.execSQL("INSERT INTO usageStats VALUES (20820, 60000, 'com.visible', 0)")
            db.execSQL("INSERT INTO usageStats VALUES (20820, 45000, 'com.secret', 1)")
            db.execSQL("INSERT INTO lastUsed VALUES ('com.visible', 999999)")
            db.execSQL("INSERT INTO colors VALUES ('com.visible', 16711680, 1)")
            db.execSQL("INSERT INTO usageIntervals VALUES (1000, 61000, 'com.visible')")
            db.execSQL("INSERT INTO screenEvents VALUES (5000, 15)")
            db.execSQL("INSERT INTO screenEvents VALUES (6000, 18)")
        }

        val migrated = Room.databaseBuilder(context, HistoryDatabase::class.java, dbName)
            .addMigrations(*HistoryDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            assertThat(migrated.getUsageStatsDao().getTotalTimeUsed(20820L)).isEqualTo(60_000L)
            assertThat(migrated.getUsageStatsDao().getHiddenAmount()).isEqualTo(1)
            assertThat(migrated.getLastUsedDao().getLastUsedStats().toList())
                .containsExactly(LastUsedStat("com.visible", 999_999L))
            assertThat(migrated.getAppColorDao().getAppColor("com.visible"))
                .isEqualTo(AppColor("com.visible", 16711680, 1))
            assertThat(migrated.getUsageIntervalDao().getByApp("com.visible"))
                .containsExactly(UsageInterval(1_000L, 61_000L, "com.visible"))
            assertThat(migrated.getScreenEventDao().getCount()).isEqualTo(2)

            // Composite PK now allows SCREEN_ON (15) & KEYGUARD_HIDDEN (18) at exact same ms
            migrated.getScreenEventDao().insert(listOf(ScreenEvent(5_000L, ScreenEvent.KEYGUARD_HIDDEN)))
            assertThat(migrated.getScreenEventDao().getCount()).isEqualTo(3)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migration9To10_dropsBrowserTablesAndPreservesAllScreenEventsAndIntervals() {
        val dbName = "mig-v9-to-v10"
        createRawDatabase(dbName, 9) { db ->
            db.execSQL("CREATE TABLE `apps` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `applicationId` TEXT NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX `index_apps_applicationId` ON `apps` (`applicationId`)")
            db.execSQL("CREATE TABLE `usageStats` (`day` INTEGER NOT NULL, `timeUsed` INTEGER NOT NULL, `appId` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, PRIMARY KEY(`day`, `appId`))")
            db.execSQL("CREATE TABLE `lastUsed` (`appId` INTEGER NOT NULL, `lastUsed` INTEGER NOT NULL, PRIMARY KEY(`appId`))")
            db.execSQL("CREATE TABLE `colors` (`appId` INTEGER NOT NULL, `color` INTEGER NOT NULL, `priority` INTEGER NOT NULL, PRIMARY KEY(`appId`))")
            db.execSQL("CREATE TABLE `usageIntervals` (`beginTime` INTEGER NOT NULL, `endTime` INTEGER NOT NULL, `appId` INTEGER NOT NULL, PRIMARY KEY(`beginTime`, `appId`))")
            db.execSQL("CREATE INDEX `index_usageIntervals_appId` ON `usageIntervals` (`appId`)")
            db.execSQL("CREATE TABLE `screenEvents` (`timestamp` INTEGER NOT NULL, `eventType` INTEGER NOT NULL, PRIMARY KEY(`timestamp`))")
            db.execSQL("CREATE TABLE `hostnames` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `hostname` TEXT NOT NULL)")
            db.execSQL("CREATE TABLE `browserTabSessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `appId` INTEGER NOT NULL, `hostnameId` INTEGER NOT NULL, `openedAt` INTEGER NOT NULL, `closedAt` INTEGER, `privacyMode` INTEGER NOT NULL, `urlConfidence` INTEGER NOT NULL, `closeReason` INTEGER)")

            db.execSQL("INSERT INTO apps(id, applicationId) VALUES (1, 'com.keep.me')")
            db.execSQL("INSERT INTO usageIntervals VALUES (10000, 20000, 1)")
            db.execSQL("INSERT INTO usageStats VALUES (20820, 10000, 1, 0)")
            db.execSQL("INSERT INTO screenEvents VALUES (10000, 15)")
            db.execSQL("INSERT INTO hostnames(id, hostname) VALUES (1, 'example.com')")
            db.execSQL("INSERT INTO browserTabSessions VALUES (1, 1, 1, 10000, 20000, 0, 2, 1)")
        }

        val migrated = Room.databaseBuilder(context, HistoryDatabase::class.java, dbName)
            .addMigrations(*HistoryDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val tables = mutableSetOf<String>()
            migrated.openHelper.writableDatabase.query("SELECT name FROM sqlite_master WHERE type='table'").use { c ->
                while (c.moveToNext()) tables += c.getString(0)
            }
            assertThat(tables).doesNotContain("browserTabSessions")
            assertThat(tables).doesNotContain("hostnames")
            assertThat(migrated.getUsageIntervalDao().getCount()).isEqualTo(1)
            assertThat(migrated.getScreenEventDao().getCount()).isEqualTo(1)
            assertThat(migrated.getUsageStatsDao().getTotalTimeUsed(20820L)).isEqualTo(10_000L)
        } finally {
            migrated.close()
        }
    }

    // --- 2. Forever Retention Invariant (2026–2028, 400+ days, >500 apps chunking) ---

    @Test
    fun foreverRetention_400DaysAcross2026To2028AndOver500AppsNeverPruned() {
        val db = inMemoryDb()
        try {
            val utc = ZoneOffset.UTC
            val startDate = LocalDate.of(2026, 11, 15)
            val totalDays = 430 // Covers late 2026, ALL 365 days of 2027, and early 2028

            val intervals = ArrayList<UsageInterval>(totalDays)
            val screenEvents = ArrayList<ScreenEvent>(totalDays * 2)
            val lastUsed = HashMap<String, Long>()

            // Seed >550 distinct packages on day 0 to exercise 500-item chunking in BaseAppDao.resolveAppIds
            val manyAppsStats = (1..550).map { i ->
                SimpleUsageStat(startDate.toEpochDay(), 1_000L, "com.chunk.app$i", false)
            }
            db.getUsageStatsDao().insert(manyAppsStats)

            for (offset in 0 until totalDays) {
                val date = startDate.plusDays(offset.toLong())
                val begin = date.atTime(9, 0).atZone(utc).toInstant().toEpochMilli()
                val end = begin + 30L * 60_000L
                val pkg = "com.daily.app${offset % 10}"
                intervals += UsageInterval(begin, end, pkg)
                screenEvents += ScreenEvent(begin, ScreenEvent.SCREEN_ON)
                screenEvents += ScreenEvent(begin, ScreenEvent.KEYGUARD_HIDDEN)
                lastUsed[pkg] = end
            }

            db.getUsageIntervalDao().insertNonOverlapping(intervals)
            db.getScreenEventDao().insert(screenEvents)
            db.getLastUsedDao().insert(lastUsed)
            for (offset in 0 until totalDays) {
                val d = startDate.plusDays(offset.toLong())
                val ds = d.atStartOfDay(utc).toInstant().toEpochMilli()
                val de = d.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli()
                db.getUsageStatsDao().replaceFromIntervals(
                    d.toEpochDay(),
                    db.getUsageIntervalDao().getByTimeRange(ds, de),
                    utc
                )
            }

            // Simulate additional newer syncs in 2028 -> old 2026 & 2027 rows MUST NEVER be pruned
            val late2028 = LocalDate.of(2028, 12, 31)
            val lateBegin = late2028.atTime(12, 0).atZone(utc).toInstant().toEpochMilli()
            db.getUsageIntervalDao().insertNonOverlapping(listOf(UsageInterval(lateBegin, lateBegin + 60_000L, "com.future")))
            db.getUsageStatsDao().replaceFromIntervals(
                late2028.toEpochDay(),
                listOf(UsageInterval(lateBegin, lateBegin + 60_000L, "com.future")),
                utc
            )

            assertThat(db.getUsageIntervalDao().getCount()).isEqualTo(totalDays + 1)
            assertThat(db.getScreenEventDao().getCount()).isEqualTo(totalDays * 2)
            assertThat(db.getUsageStatsDao().getMinimumDay()).isEqualTo(startDate.toEpochDay())
            assertThat(db.getUsageStatsDao().getMaximumDay()).isEqualTo(late2028.toEpochDay())
            assertThat(db.getUsageStatsDao().getDaysStoredAmount()).isEqualTo(totalDays + 1)
        } finally {
            db.close()
        }
    }

    // --- 3. Strict DAO Edge Cases (Intra-batch overlap, touching, midnight clamping, DST, monotonic LastUsed) ---

    @Test
    fun usageIntervalDao_rejectsIntraBatchOverlapsZeroNegativeAndAllowsTouchingAndDifferentApps() {
        val db = inMemoryDb()
        try {
            val dao = db.getUsageIntervalDao()
            dao.insertNonOverlapping(
                listOf(
                    UsageInterval(1_000L, 1_000L, "com.a"), // zero -> rejected
                    UsageInterval(5_000L, 2_000L, "com.a"), // negative -> rejected
                    UsageInterval(1_000L, 4_000L, "com.a"), // kept
                    UsageInterval(3_000L, 6_000L, "com.a"), // intra-batch overlap with [1000,4000] -> rejected!
                    UsageInterval(4_000L, 7_000L, "com.a"), // touching [1000,4000] -> accepted!
                    UsageInterval(2_000L, 5_000L, "com.b")  // different app overlapping com.a -> accepted!
                )
            )

            assertThat(dao.getByApp("com.a")).containsExactly(
                UsageInterval(1_000L, 4_000L, "com.a"),
                UsageInterval(4_000L, 7_000L, "com.a")
            ).inOrder()
            assertThat(dao.getByApp("com.b")).containsExactly(UsageInterval(2_000L, 5_000L, "com.b"))
            assertThat(dao.getLatestEndTime()).isEqualTo(7_000L)
        } finally {
            db.close()
        }
    }

    @Test
    fun replaceFromIntervals_clampsCrossMidnightWithoutDoubleCountingAndPreservesHidden() {
        val db = inMemoryDb()
        try {
            val utc = ZoneOffset.UTC
            val day1 = LocalDate.of(2027, 7, 1)
            val day2 = LocalDate.of(2027, 7, 2)
            val d1Start = day1.atStartOfDay(utc).toInstant().toEpochMilli()
            val d2Start = day2.atStartOfDay(utc).toInstant().toEpochMilli()
            val d3Start = day2.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli()

            // Session 23:45 on day1 -> 00:15 on day2 (30 min total)
            val spanning = UsageInterval(d2Start - 15L * 60_000L, d2Start + 15L * 60_000L, "com.night")
            val hiddenApp = UsageInterval(d1Start + 3_600_000L, d1Start + 4_200_000L, "com.hidden")

            db.getUsageIntervalDao().insertNonOverlapping(listOf(spanning, hiddenApp))
            db.getUsageStatsDao().insert(listOf(SimpleUsageStat(day1.toEpochDay(), 100L, "com.hidden", true)))

            db.getUsageStatsDao().replaceFromIntervals(
                day1.toEpochDay(),
                db.getUsageIntervalDao().getByTimeRange(d1Start, d2Start),
                utc
            )
            db.getUsageStatsDao().replaceFromIntervals(
                day2.toEpochDay(),
                db.getUsageIntervalDao().getByTimeRange(d2Start, d3Start),
                utc
            )

            assertThat(db.getUsageStatsDao().getTotalTimeUsed(day1.toEpochDay())).isEqualTo(15L * 60_000L)
            assertThat(db.getUsageStatsDao().getTotalTimeUsed(day2.toEpochDay())).isEqualTo(15L * 60_000L)
            assertThat(db.getUsageStatsDao().getTotalTimeUsed()).isEqualTo(30L * 60_000L)
            assertThat(db.getUsageStatsDao().getHiddenAmount()).isEqualTo(1)

            // Gap-filling in getTotalTimePerDay
            val day4 = LocalDate.of(2027, 7, 4)
            db.getUsageStatsDao().insert(listOf(SimpleUsageStat(day4.toEpochDay(), 5_000L, "com.night", false)))
            val perDay = db.getUsageStatsDao().getTotalTimePerDay()
            assertThat(perDay[day1.plusDays(2).toEpochDay()]).isEqualTo(0L)
            assertThat(perDay[day4.toEpochDay()]).isEqualTo(5_000L)
        } finally {
            db.close()
        }
    }

    @Test
    fun lastUsedDao_isStrictlyMonotonicAndEmptyDbReturnsNullSafely() {
        val db = inMemoryDb()
        try {
            assertThat(db.getUsageStatsDao().getMinimumDay()).isNull()
            assertThat(db.getUsageStatsDao().getMaximumDay()).isNull()
            assertThat(db.getUsageStatsDao().getTotalTimeUsed()).isEqualTo(0L)
            assertThat(db.getUsageIntervalDao().getLatestEndTime()).isNull()

            val lastUsed = db.getLastUsedDao()
            lastUsed.insert(mapOf("com.a" to 5_000L))
            lastUsed.insert(mapOf("com.a" to 2_000L)) // Older timestamp MUST NOT overwrite 5_000L
            lastUsed.insert(mapOf("com.a" to 9_000L))

            assertThat(lastUsed.getLastUsedStats().toList()).containsExactly(LastUsedStat("com.a", 9_000L))
        } finally {
            db.close()
        }
    }

    // --- 4. Singleton & Multi-Threaded Concurrency Stress Test ---

    @Test
    fun singletonAndConcurrentReadsWritesSucceedWithoutLocksOrLostRows() {
        val db1 = HistoryDatabase.get(context)
        val db2 = HistoryDatabase.get(context)
        assertThat(db1).isSameInstanceAs(db2)

        val threadCount = 8
        val perThread = 25
        val pool = Executors.newFixedThreadPool(threadCount)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)
        val error = AtomicReference<Throwable?>(null)

        for (t in 0 until threadCount) {
            pool.execute {
                try {
                    startLatch.await(5, TimeUnit.SECONDS)
                    val db = HistoryDatabase.get(context)
                    for (i in 0 until perThread) {
                        val base = (t * 1_000_000L) + (i * 10_000L) + 1_000L
                        db.getUsageIntervalDao().insertNonOverlapping(
                            listOf(UsageInterval(base, base + 5_000L, "com.thread.$t"))
                        )
                        db.getScreenEventDao().insert(listOf(ScreenEvent(base, ScreenEvent.SCREEN_ON)))
                        db.getLastUsedDao().insert(mapOf("com.thread.$t" to base + 5_000L))
                        db.getUsageIntervalDao().getByApp("com.thread.$t")
                    }
                } catch (e: Throwable) {
                    error.compareAndSet(null, e)
                } finally {
                    doneLatch.countDown()
                }
            }
        }

        startLatch.countDown()
        assertThat(doneLatch.await(30, TimeUnit.SECONDS)).isTrue()

        val counts = pool.submit<Pair<Int, Int>> {
            db1.getUsageIntervalDao().getCount() to db1.getScreenEventDao().getCount()
        }.get(5, TimeUnit.SECONDS)
        pool.shutdownNow()

        assertThat(error.get()).isNull()
        assertThat(counts.first).isEqualTo(threadCount * perThread)
        assertThat(counts.second).isEqualTo(threadCount * perThread)
    }

    // --- 5. WAL Checkpointing Before Raw File Copy ---

    @Test
    fun checkpointWalFlushesPendingWalFramesIntoMainSqliteFile() {
        val dbName = "wal-test-db"
        val db = Room.databaseBuilder(context, HistoryDatabase::class.java, dbName)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()
        try {
            db.getUsageIntervalDao().insertNonOverlapping(
                listOf(UsageInterval(100_000L, 160_000L, "com.wal.app"))
            )
            db.getScreenEventDao().insert(
                listOf(
                    ScreenEvent(100_000L, ScreenEvent.SCREEN_ON),
                    ScreenEvent(100_000L, ScreenEvent.KEYGUARD_HIDDEN)
                )
            )

            // Flush WAL into main DB file while DB stays open
            db.checkpointWal()

            // Copy ONLY the main database file (no -wal / -shm) to an isolated file
            val srcFile = context.getDatabasePath(dbName)
            val isolatedCopy = File(context.cacheDir, "wal_isolated_${System.nanoTime()}.sqlite3")
            try {
                srcFile.copyTo(isolatedCopy, overwrite = true)

                SQLiteDatabase.openDatabase(isolatedCopy.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { ro ->
                    ro.rawQuery("PRAGMA integrity_check", null).use { c ->
                        assertThat(c.moveToFirst()).isTrue()
                        assertThat(c.getString(0)).isEqualTo("ok")
                    }
                    ro.rawQuery("SELECT COUNT(*) FROM usageIntervals", null).use { c ->
                        assertThat(c.moveToFirst()).isTrue()
                        assertThat(c.getLong(0)).isEqualTo(1L)
                    }
                    ro.rawQuery("SELECT COUNT(*) FROM screenEvents", null).use { c ->
                        assertThat(c.moveToFirst()).isTrue()
                        assertThat(c.getLong(0)).isEqualTo(2L)
                    }
                }
            } finally {
                isolatedCopy.delete()
            }
        } finally {
            db.close()
        }
    }

    private fun createRawDatabase(name: String, version: Int, onCreate: (SupportSQLiteDatabase) -> Unit) {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) = onCreate(db)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            helper.writableDatabase
        }
    }
}
