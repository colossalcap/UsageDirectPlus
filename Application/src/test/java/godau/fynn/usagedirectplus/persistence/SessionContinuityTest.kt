package godau.fynn.usagedirectplus.persistence

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import android.os.UserManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.wrapper.EventLogWrapper
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowUsageStatsManager
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * Runs real syncs against a system event log that honours the requested time range,
 * to check that a session is stored whole no matter when a sync happens.
 */
@RunWith(RobolectricTestRunner::class)
class SessionContinuityTest {

    private val zone = ZoneOffset.UTC
    private val monday = LocalDate.of(2027, 6, 14)
    private val tuesday = monday.plusDays(1)
    private val video = "com.video"

    private lateinit var context: Context
    private lateinit var db: HistoryDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HistoryDatabase.resetInstanceForTesting()
        prefs().edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java).allowMainThreadQueries().build()
        HistoryDatabase.setInstanceForTesting(db)
        Shadows.shadowOf(context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager)
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        Shadows.shadowOf(context.getSystemService(Context.USER_SERVICE) as UserManager).setUserUnlocked(true)
        // The syncs run in the background, so this app itself is not on screen
        Shadows.shadowOf(context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).setProcesses(emptyList())
    }

    @After
    fun tearDown() {
        HistoryDatabase.resetInstanceForTesting()
        prefs().edit().clear().commit()
    }

    private fun prefs() = context.getSharedPreferences(HistoryDatabase.DATABASE_NAME, Context.MODE_PRIVATE)

    private fun at(day: LocalDate, hour: Int, minute: Int = 0): Long =
        day.atTime(LocalTime.of(hour, minute)).toInstant(zone).toEpochMilli()

    private fun event(type: Int, time: Long, pkg: String = video, cls: String = "Main") {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        Shadows.shadowOf(manager).addEvent(
            ShadowUsageStatsManager.EventBuilder.buildEvent()
                .setPackage(pkg).setClass(cls).setEventType(type).setTimeStamp(time).build()
        )
    }

    private fun session(begin: Long, end: Long, pkg: String = video, cls: String = "Main") {
        event(UsageEvents.Event.ACTIVITY_RESUMED, begin, pkg, cls)
        event(UsageEvents.Event.ACTIVITY_PAUSED, end, pkg, cls)
    }

    private fun syncAt(now: Long) {
        val result = UsageSyncWorker.sync(context, EventLogWrapper(context) { now }, now, zone)
        assertThat(result).isInstanceOf(SyncResult.Success::class.java)
    }

    private fun minutesOn(day: LocalDate) = db.getUsageStatsDao().getTotalTimeUsed(day.toEpochDay()) / 60_000L

    @Test
    fun sessionOpenDuringBackgroundSyncIsStoredWhole() {
        session(at(monday, 20), at(monday, 22))

        syncAt(at(monday, 21))
        syncAt(at(monday, 23))

        assertThat(minutesOn(monday)).isEqualTo(120)
    }

    @Test
    fun sessionAcrossMidnightCountsOnBothDays() {
        session(at(monday, 23, 30), at(tuesday, 0, 45))

        syncAt(at(monday, 18))
        syncAt(at(tuesday, 9))

        assertThat(minutesOn(monday)).isEqualTo(30)
        assertThat(minutesOn(tuesday)).isEqualTo(45)
    }

    @Test
    fun crashedActivityDoesNotHideLaterSessions() {
        event(UsageEvents.Event.ACTIVITY_RESUMED, at(monday, 8), cls = "Crashed")
        session(at(monday, 10), at(monday, 11), cls = "Player")

        syncAt(at(monday, 12))

        assertThat(minutesOn(monday)).isEqualTo(60)
    }

    @Test
    fun firstSyncAfterUpdateRepairsDaysCutShortByEarlierVersions() {
        session(at(monday, 23, 30), at(tuesday, 0, 45))
        // What version 0.9.3 stored for this session
        db.getUsageIntervalDao().insertNonOverlapping(listOf(UsageInterval(at(tuesday, 0), at(tuesday, 0, 45), video)))
        prefs().edit().putLong(UsageSyncWorker.PREF_LAST_WRITE, at(tuesday, 9)).commit()

        syncAt(at(tuesday, 10))

        assertThat(minutesOn(monday)).isEqualTo(30)
        assertThat(minutesOn(tuesday)).isEqualTo(45)
        assertThat(db.getUsageIntervalDao().getCount()).isEqualTo(1)
    }
}
