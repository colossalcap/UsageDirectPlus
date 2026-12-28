package godau.fynn.usagedirectplus.persistence

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class ScreenEventStrictTest {

    private lateinit var db: HistoryDatabase
    private lateinit var dao: ScreenEventDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            HistoryDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.getScreenEventDao()
    }

    @After
    fun tearDown() {
        db.close()
        try { unmockkConstructor(UsageEvents.Event::class) } catch (_: Exception) {}
    }

    @Test
    fun emptyTableQueriesReturnNullAndZeroSafely() {
        assertThat(dao.getFirstScreenEventTimestamp()).isNull()
        assertThat(dao.getCount()).isEqualTo(0)
        assertThat(dao.getUnlockCount(0L, Long.MAX_VALUE)).isEqualTo(0)
        assertThat(dao.getByTimeRange(0L, Long.MAX_VALUE)).isEmpty()
        assertThat(dao.getKeyguardEvents(0L, Long.MAX_VALUE)).isEmpty()
    }

    @Test
    fun compositePrimaryKeyPreservesScreenOnAndKeyguardHiddenAtExactSameMillisecond() {
        // Common on ColorOS/Android: SCREEN_ON (15) and KEYGUARD_HIDDEN (18) fire at identical ms
        val ts = 1_800_000_000_000L
        dao.insert(
            listOf(
                ScreenEvent(ts, ScreenEvent.SCREEN_ON),
                ScreenEvent(ts, ScreenEvent.KEYGUARD_HIDDEN),
                // Exact duplicates must be ignored idempotently
                ScreenEvent(ts, ScreenEvent.SCREEN_ON),
                ScreenEvent(ts, ScreenEvent.KEYGUARD_HIDDEN)
            )
        )

        assertThat(dao.getCount()).isEqualTo(2)
        assertThat(dao.getByTimeRange(ts, ts)).containsExactly(
            ScreenEvent(ts, ScreenEvent.SCREEN_ON),
            ScreenEvent(ts, ScreenEvent.KEYGUARD_HIDDEN)
        ).inOrder()
        assertThat(dao.getUnlockCount(ts, ts)).isEqualTo(1)
        assertThat(dao.getKeyguardEvents(ts, ts)).containsExactly(ScreenEvent(ts, ScreenEvent.KEYGUARD_HIDDEN))
    }

    @Test
    fun unlockCountingRespectsInclusiveDayBoundariesAcrossMidnight() {
        val utc = ZoneOffset.UTC
        val day1 = LocalDate.of(2027, 5, 1)
        val day2 = LocalDate.of(2027, 5, 2)
        val d1Start = day1.atStartOfDay(utc).toInstant().toEpochMilli()
        val d2Start = day2.atStartOfDay(utc).toInstant().toEpochMilli()
        val d3Start = day2.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli()

        dao.insert(
            listOf(
                ScreenEvent(d1Start, ScreenEvent.KEYGUARD_HIDDEN),
                ScreenEvent(d2Start - 1L, ScreenEvent.KEYGUARD_HIDDEN),
                ScreenEvent(d2Start - 1L, ScreenEvent.SCREEN_ON),
                ScreenEvent(d2Start, ScreenEvent.KEYGUARD_HIDDEN),
                ScreenEvent(d2Start + 5_000L, ScreenEvent.KEYGUARD_SHOWN),
                ScreenEvent(d2Start + 10_000L, ScreenEvent.KEYGUARD_HIDDEN)
            )
        )

        assertThat(dao.getUnlockCount(d1Start, d2Start - 1L)).isEqualTo(2)
        assertThat(dao.getUnlockCount(d2Start, d3Start - 1L)).isEqualTo(2)
        assertThat(dao.getFirstScreenEventTimestamp()).isEqualTo(d1Start)
    }

    @Test
    fun calculateScreenOnDuration_normalCyclesUnsortedAndIgnoresKeyguardEvents() {
        val events = listOf(
            ScreenEvent(50_000L, ScreenEvent.SCREEN_OFF),
            ScreenEvent(20_000L, ScreenEvent.KEYGUARD_HIDDEN),
            ScreenEvent(10_000L, ScreenEvent.SCREEN_ON),
            ScreenEvent(70_000L, ScreenEvent.SCREEN_ON),
            ScreenEvent(85_000L, ScreenEvent.SCREEN_OFF),
            ScreenEvent(75_000L, ScreenEvent.KEYGUARD_SHOWN)
        )

        val duration = ScreenEventDao.calculateScreenOnDuration(events, 0L, 100_000L)

        // [10_000..50_000] (40s) + [70_000..85_000] (15s) = 55_000ms
        assertThat(duration).isEqualTo(55_000L)
    }

    @Test
    fun calculateScreenOnDuration_handlesDuplicateOnOffAndOrphanedBoundaries() {
        // Duplicate ON uses first ON; duplicate OFF ignores second OFF
        val dupEvents = listOf(
            ScreenEvent(1_000L, ScreenEvent.SCREEN_ON),
            ScreenEvent(2_000L, ScreenEvent.SCREEN_ON),
            ScreenEvent(5_000L, ScreenEvent.SCREEN_OFF),
            ScreenEvent(7_000L, ScreenEvent.SCREEN_OFF)
        )
        assertThat(ScreenEventDao.calculateScreenOnDuration(dupEvents, 0L, 10_000L)).isEqualTo(4_000L)

        // First event is SCREEN_OFF inside window -> screen was on since windowStart
        // Last event is SCREEN_ON inside window -> screen stays on until windowEnd
        val orphanEvents = listOf(
            ScreenEvent(2_000L, ScreenEvent.SCREEN_OFF),
            ScreenEvent(8_000L, ScreenEvent.SCREEN_ON)
        )
        assertThat(ScreenEventDao.calculateScreenOnDuration(orphanEvents, 0L, 10_000L)).isEqualTo(4_000L)
    }

    @Test
    fun calculateScreenOnDuration_clampsMidnightSpanningAndIgnoresPreWindowOff() {
        val windowStart = 100_000L
        val windowEnd = 200_000L

        // ON before midnight -> OFF inside window -> ON inside window -> OFF after midnight
        val spanning = listOf(
            ScreenEvent(90_000L, ScreenEvent.SCREEN_ON),
            ScreenEvent(115_000L, ScreenEvent.SCREEN_OFF),
            ScreenEvent(180_000L, ScreenEvent.SCREEN_ON),
            ScreenEvent(250_000L, ScreenEvent.SCREEN_OFF)
        )
        // [100k..115k] (15k) + [180k..200k] (20k) = 35_000ms
        assertThat(ScreenEventDao.calculateScreenOnDuration(spanning, windowStart, windowEnd)).isEqualTo(35_000L)

        // Pre-window OFF must NOT falsely credit [windowStart, ...]
        val preWindowOff = listOf(
            ScreenEvent(90_000L, ScreenEvent.SCREEN_OFF),
            ScreenEvent(120_000L, ScreenEvent.SCREEN_ON),
            ScreenEvent(130_000L, ScreenEvent.SCREEN_OFF)
        )
        assertThat(ScreenEventDao.calculateScreenOnDuration(preWindowOff, windowStart, windowEnd)).isEqualTo(10_000L)

        // Invalid / empty windows
        assertThat(ScreenEventDao.calculateScreenOnDuration(spanning, 200_000L, 100_000L)).isEqualTo(0L)
        assertThat(ScreenEventDao.calculateScreenOnDuration(emptyList(), windowStart, windowEnd)).isEqualTo(0L)
    }
}
