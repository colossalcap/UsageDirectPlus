package godau.fynn.usagedirectplus.persistence

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HistoryDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        requireNotNull(HistoryDatabase::class.java.canonicalName),
        FrameworkSQLiteOpenHelperFactory()
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "history-migration-test"

    @After
    fun tearDown() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrate6To10_normalizesAppIdsPreservesDataAndUpgradesScreenEventsPK() {
        helper.createDatabase(databaseName, 6).apply {
            execSQL("INSERT INTO usageStats(day, timeUsed, applicationId, hidden) VALUES (1, 100, 'com.a', 0)")
            execSQL("INSERT INTO usageStats(day, timeUsed, applicationId, hidden) VALUES (1, 75, 'com.b', 1)")
            execSQL("INSERT INTO usageStats(day, timeUsed, applicationId, hidden) VALUES (2, 250, 'com.only.stats', 0)")
            execSQL("INSERT INTO lastUsed(applicationId, lastUsed) VALUES ('com.a', 111)")
            execSQL("INSERT INTO lastUsed(applicationId, lastUsed) VALUES ('com.only.last', 222)")
            execSQL("INSERT INTO colors(applicationId, color, priority) VALUES ('com.a', 123, 2)")
            execSQL("INSERT INTO colors(applicationId, color, priority) VALUES ('com.only.color', 456, 1)")
            execSQL("INSERT INTO usageIntervals(beginTime, endTime, applicationId) VALUES (1000, 2000, 'com.a')")
            execSQL("INSERT INTO usageIntervals(beginTime, endTime, applicationId) VALUES (3000, 5000, 'com.a')")
            execSQL("INSERT INTO usageIntervals(beginTime, endTime, applicationId) VALUES (4000, 6000, 'com.b')")
            execSQL("INSERT INTO screenEvents(timestamp, eventType) VALUES (1000, 17)")
            execSQL("INSERT INTO screenEvents(timestamp, eventType) VALUES (2000, 18)")
            close()
        }

        helper.runMigrationsAndValidate(databaseName, 10, true, *HistoryDatabase.ALL_MIGRATIONS)

        val db = Room.databaseBuilder(context, HistoryDatabase::class.java, databaseName)
            .addMigrations(*HistoryDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            assertThat(db.getUsageIntervalDao().getByApp("com.a").map(UsageInterval::beginTime))
                .containsExactly(1000L, 3000L).inOrder()
            assertThat(db.getUsageStatsDao().getUsageStats().map(SimpleUsageStat::applicationId))
                .containsExactly("com.a", "com.only.stats").inOrder()
            assertThat(db.getLastUsedDao().getLastUsedStats().toList())
                .containsExactly(
                    LastUsedStat("com.a", 111),
                    LastUsedStat("com.only.last", 222)
                )
            assertThat(db.getAppColorDao().getAppColor("com.only.color"))
                .isEqualTo(AppColor("com.only.color", 456, 1))
            assertThat(db.getScreenEventDao().getUnlockCount(0, 5_000)).isEqualTo(1)

            // Composite PK allows SCREEN_ON + KEYGUARD_HIDDEN at identical ms
            db.getScreenEventDao().insert(listOf(ScreenEvent(2000L, ScreenEvent.SCREEN_ON)))
            assertThat(db.getScreenEventDao().getCount()).isEqualTo(3)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrate9To10_dropsEmptyBrowserTablesAndKeepsUsageHistory() {
        helper.createDatabase(databaseName, 9).apply {
            execSQL("INSERT INTO apps(id, applicationId) VALUES (1, 'com.android.chrome')")
            execSQL("INSERT INTO usageIntervals(beginTime, endTime, appId) VALUES (1000, 2000, 1)")
            execSQL("INSERT INTO screenEvents(timestamp, eventType) VALUES (1000, 15)")
            close()
        }

        helper.runMigrationsAndValidate(databaseName, 10, true, *HistoryDatabase.ALL_MIGRATIONS)

        val db = Room.databaseBuilder(context, HistoryDatabase::class.java, databaseName)
            .addMigrations(*HistoryDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            assertThat(db.getUsageIntervalDao().getByApp("com.android.chrome"))
                .containsExactly(UsageInterval(1000L, 2000L, "com.android.chrome"))
            assertThat(db.getScreenEventDao().getCount()).isEqualTo(1)
        } finally {
            db.close()
        }
    }
}
