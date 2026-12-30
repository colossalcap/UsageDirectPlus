package godau.fynn.usagedirectplus.persistence

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.LocalDate

@Database(
    version = 10,
    entities = [
        StoredUsageStat::class, StoredLastUsedStat::class, StoredAppColor::class,
        StoredUsageInterval::class, StoredApp::class, ScreenEvent::class
    ]
)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun getUsageStatsDao(): UsageStatsDao
    abstract fun getLastUsedDao(): LastUsedDao
    abstract fun getAppColorDao(): AppColorDao
    abstract fun getWeeklyDao(): WeeklyAverageDao
    abstract fun getUsageIntervalDao(): UsageIntervalDao
    abstract fun getScreenEventDao(): ScreenEventDao

    fun checkpointWal() {
        openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    }

    companion object {
        private const val TAG = "HistoryDatabase"
        const val DATABASE_NAME = "history"
        internal const val LAST_VACUUMED_VERSION_KEY = "lastVacuumedVersion"
        internal val EXPORT_LOCK = Any()

        @Volatile
        private var instance: HistoryDatabase? = null

        @JvmStatic
        fun get(context: Context): HistoryDatabase {
            instance?.let { return it }
            return synchronized(this) {
                instance?.let { return it }
                val appContext = context.applicationContext
                Room.databaseBuilder(appContext, HistoryDatabase::class.java, DATABASE_NAME)
                    .addMigrations(*ALL_MIGRATIONS)
                    .addCallback(createVacuumCallback(appContext))
                    .build()
                    .also { instance = it }
            }
        }

        internal fun setInstanceForTesting(db: HistoryDatabase?) = synchronized(this) { instance = db }

        internal fun resetInstanceForTesting() = synchronized(this) {
            try { instance?.close() } catch (_: Exception) {}
            instance = null
        }

        private fun createVacuumCallback(context: Context) = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                prefs(context).edit().putInt(LAST_VACUUMED_VERSION_KEY, userVersion(db)).apply()
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                val ver = userVersion(db)
                val p = prefs(context)
                if (p.getInt(LAST_VACUUMED_VERSION_KEY, 0) >= ver) return
                try {
                    db.execSQL("VACUUM")
                    p.edit().putInt(LAST_VACUUMED_VERSION_KEY, ver).apply()
                } catch (e: Exception) {
                    Log.w(TAG, "VACUUM after upgrade failed", e)
                }
            }
        }

        private fun prefs(context: Context) = context.getSharedPreferences(DATABASE_NAME, Context.MODE_PRIVATE)
        private fun userVersion(db: SupportSQLiteDatabase) =
            db.query("PRAGMA user_version").use { if (it.moveToFirst()) it.getInt(0) else 0 }

        private fun mig(from: Int, to: Int, block: (SupportSQLiteDatabase) -> Unit) =
            object : Migration(from, to) { override fun migrate(db: SupportSQLiteDatabase) = block(db) }

        internal val MIGRATION_1_2 = mig(1, 2) { db ->
            db.execSQL("CREATE TABLE mig_usageStats(day INTEGER NOT NULL, timeUsed INTEGER NOT NULL, applicationId TEXT NOT NULL, PRIMARY KEY(day, applicationId))")
            db.query("SELECT day, month, year, timeUsed, applicationId FROM usageStats").use { c ->
                while (c.moveToNext()) {
                    val date = LocalDate.of(c.getInt(2), c.getInt(1) + 1, c.getInt(0)).toEpochDay()
                    db.insert("mig_usageStats", SQLiteDatabase.CONFLICT_NONE, ContentValues(3).apply {
                        put("day", date); put("timeUsed", c.getLong(3)); put("applicationId", c.getString(4))
                    })
                }
            }
            db.execSQL("DROP TABLE usageStats")
            db.execSQL("ALTER TABLE mig_usageStats RENAME TO usageStats")
        }

        internal val MIGRATION_2_3 = mig(2, 3) { db ->
            db.execSQL("CREATE TABLE `lastUsed` (`applicationId` TEXT NOT NULL, `lastUsed` INTEGER NOT NULL, PRIMARY KEY(`applicationId`))")
        }

        internal val MIGRATION_3_4 = mig(3, 4) { db ->
            db.execSQL("ALTER TABLE usageStats ADD COLUMN `hidden` INTEGER NOT NULL DEFAULT(0)")
        }

        internal val MIGRATION_4_5 = mig(4, 5) { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `colors` (`applicationId` TEXT NOT NULL, `color` INTEGER NOT NULL, `priority` INTEGER NOT NULL, PRIMARY KEY(`applicationId`))")
        }

        internal val MIGRATION_5_6 = mig(5, 6) { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `usageIntervals` (`beginTime` INTEGER NOT NULL, `endTime` INTEGER NOT NULL, `applicationId` TEXT NOT NULL, PRIMARY KEY(`beginTime`, `applicationId`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_usageIntervals_applicationId` ON `usageIntervals` (`applicationId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_usageIntervals_beginTime` ON `usageIntervals` (`beginTime`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `screenEvents` (`timestamp` INTEGER NOT NULL, `eventType` INTEGER NOT NULL, PRIMARY KEY(`timestamp`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_screenEvents_timestamp` ON `screenEvents` (`timestamp`)")
        }

        internal val MIGRATION_6_7 = mig(6, 7) { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `apps` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `applicationId` TEXT NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_apps_applicationId` ON `apps` (`applicationId`)")
            db.execSQL("INSERT OR IGNORE INTO `apps` (`applicationId`) SELECT `applicationId` FROM `usageIntervals` UNION SELECT `applicationId` FROM `usageStats` UNION SELECT `applicationId` FROM `lastUsed` UNION SELECT `applicationId` FROM `colors`")
            db.execSQL("CREATE TABLE IF NOT EXISTS `usageStats_new` (`day` INTEGER NOT NULL, `timeUsed` INTEGER NOT NULL, `appId` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, PRIMARY KEY(`day`, `appId`))")
            db.execSQL("INSERT INTO `usageStats_new` (`day`, `timeUsed`, `appId`, `hidden`) SELECT u.`day`, u.`timeUsed`, a.`id`, u.`hidden` FROM `usageStats` u INNER JOIN `apps` a ON a.`applicationId` = u.`applicationId`")
            db.execSQL("CREATE TABLE IF NOT EXISTS `lastUsed_new` (`appId` INTEGER NOT NULL, `lastUsed` INTEGER NOT NULL, PRIMARY KEY(`appId`))")
            db.execSQL("INSERT INTO `lastUsed_new` (`appId`, `lastUsed`) SELECT a.`id`, l.`lastUsed` FROM `lastUsed` l INNER JOIN `apps` a ON a.`applicationId` = l.`applicationId`")
            db.execSQL("CREATE TABLE IF NOT EXISTS `colors_new` (`appId` INTEGER NOT NULL, `color` INTEGER NOT NULL, `priority` INTEGER NOT NULL, PRIMARY KEY(`appId`))")
            db.execSQL("INSERT INTO `colors_new` (`appId`, `color`, `priority`) SELECT a.`id`, c.`color`, c.`priority` FROM `colors` c INNER JOIN `apps` a ON a.`applicationId` = c.`applicationId`")
            db.execSQL("CREATE TABLE IF NOT EXISTS `usageIntervals_new` (`beginTime` INTEGER NOT NULL, `endTime` INTEGER NOT NULL, `appId` INTEGER NOT NULL, PRIMARY KEY(`beginTime`, `appId`))")
            db.execSQL("INSERT INTO `usageIntervals_new` (`beginTime`, `endTime`, `appId`) SELECT i.`beginTime`, i.`endTime`, a.`id` FROM `usageIntervals` i INNER JOIN `apps` a ON a.`applicationId` = i.`applicationId`")
            for (t in listOf("usageStats", "lastUsed", "colors", "usageIntervals")) {
                db.execSQL("DROP TABLE `$t`")
                db.execSQL("ALTER TABLE `${t}_new` RENAME TO `$t`")
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_usageIntervals_appId` ON `usageIntervals` (`appId`)")
            db.execSQL("DROP INDEX IF EXISTS `index_screenEvents_timestamp`")
        }

        internal val MIGRATION_7_8 = mig(7, 8) { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `browserTabSessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `appId` INTEGER NOT NULL, `openedAt` INTEGER NOT NULL, `closedAt` INTEGER, `title` TEXT, `url` TEXT, `privacyMode` INTEGER NOT NULL, `urlConfidence` INTEGER NOT NULL, `closeReason` INTEGER)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browserTabSessions_appId` ON `browserTabSessions` (`appId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browserTabSessions_openedAt` ON `browserTabSessions` (`openedAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browserTabSessions_appId_openedAt` ON `browserTabSessions` (`appId`, `openedAt`)")
        }

        internal val MIGRATION_8_9 = mig(8, 9) { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `hostnames` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `hostname` TEXT NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_hostnames_hostname` ON `hostnames` (`hostname`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `browserTabSessions_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `appId` INTEGER NOT NULL, `hostnameId` INTEGER NOT NULL, `openedAt` INTEGER NOT NULL, `closedAt` INTEGER, `privacyMode` INTEGER NOT NULL, `urlConfidence` INTEGER NOT NULL, `closeReason` INTEGER)")
            db.execSQL("DROP TABLE `browserTabSessions`")
            db.execSQL("ALTER TABLE `browserTabSessions_new` RENAME TO `browserTabSessions`")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browserTabSessions_appId` ON `browserTabSessions` (`appId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browserTabSessions_openedAt` ON `browserTabSessions` (`openedAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browserTabSessions_appId_openedAt` ON `browserTabSessions` (`appId`, `openedAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_browserTabSessions_hostnameId` ON `browserTabSessions` (`hostnameId`)")
        }

        internal val MIGRATION_9_10 = mig(9, 10) { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `screenEvents_new` (`timestamp` INTEGER NOT NULL, `eventType` INTEGER NOT NULL, PRIMARY KEY(`timestamp`, `eventType`))")
            db.execSQL("INSERT OR IGNORE INTO `screenEvents_new` (`timestamp`, `eventType`) SELECT `timestamp`, `eventType` FROM `screenEvents`")
            db.execSQL("DROP TABLE `screenEvents`")
            db.execSQL("ALTER TABLE `screenEvents_new` RENAME TO `screenEvents`")
            // No longer recorded. Tables that still hold earlier history stay in the file, and so in every export.
            val hasBrowserHistory = db.query("SELECT 1 FROM `browserTabSessions` LIMIT 1").use { it.moveToFirst() }
            if (!hasBrowserHistory) {
                db.execSQL("DROP TABLE `browserTabSessions`")
                db.execSQL("DROP TABLE `hostnames`")
            }
        }

        internal val ALL_MIGRATIONS = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
            MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10
        )
    }
}
