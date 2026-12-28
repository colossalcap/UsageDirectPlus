package godau.fynn.usagedirectplus.wrapper

import android.app.ActivityManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.persistence.ComponentForegroundStat
import godau.fynn.usagedirectplus.persistence.ScreenEvent
import godau.fynn.usagedirectplus.persistence.UsageSyncWorker
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class EventLogCollectorStrictTest {

    private lateinit var mockContext: Context
    private lateinit var mockUsageStatsManager: UsageStatsManager
    private lateinit var mockActivityManager: ActivityManager
    private lateinit var mockPackageManager: PackageManager
    private var fakeNowMs: Long = 100_000L

    private data class EventData(
        val packageName: String?,
        val className: String?,
        val eventType: Int,
        val timeStamp: Long
    )

    @BeforeEach
    fun setUp() {
        fakeNowMs = 100_000L
        mockContext = mockk(relaxed = true)
        mockUsageStatsManager = mockk(relaxed = true)
        mockActivityManager = mockk(relaxed = true)
        mockPackageManager = mockk(relaxed = true)

        every { mockContext.getSystemService(Context.USAGE_STATS_SERVICE) } returns mockUsageStatsManager
        every { mockContext.getSystemService(Context.ACTIVITY_SERVICE) } returns mockActivityManager
        every { mockActivityManager.runningAppProcesses } returns emptyList()
        every { mockContext.packageManager } returns mockPackageManager

        mockkConstructor(UsageEvents.Event::class)
    }

    @AfterEach
    fun tearDown() {
        unmockkConstructor(UsageEvents.Event::class)
    }

    private fun mockUsageEvents(list: List<EventData>): UsageEvents {
        val mockEvents = mockk<UsageEvents>()
        var idx = 0
        var current: EventData? = null
        val hasNext = List(list.size) { true } + false
        every { mockEvents.hasNextEvent() } returnsMany hasNext
        every { mockEvents.getNextEvent(any()) } answers {
            current = list[idx++]
            true
        }
        every { anyConstructed<UsageEvents.Event>().packageName } answers { current!!.packageName }
        every { anyConstructed<UsageEvents.Event>().className } answers { current!!.className }
        every { anyConstructed<UsageEvents.Event>().eventType } answers { current!!.eventType }
        every { anyConstructed<UsageEvents.Event>().timeStamp } answers { current!!.timeStamp }
        return mockEvents
    }

    private fun wrapper(): EventLogWrapper = EventLogWrapper(mockContext) { fakeNowMs }

    @Nested
    inner class EventLogWrapperEdgeCases {

        @Test
        fun `pairs ACTIVITY_RESUMED with ACTIVITY_PAUSED, ACTIVITY_STOPPED, and END_OF_DAY`() {
            val events = mockUsageEvents(
                listOf(
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 1_000L),
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_PAUSED, 4_000L),
                    EventData("com.b", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 5_000L),
                    EventData("com.b", "Main", UsageEvents.Event.ACTIVITY_STOPPED, 9_000L),
                    EventData("com.c", "Main", UnmatchedCloseEventGuardian.CONTINUE_PREVIOUS_DAY, 10_000L),
                    EventData("com.c", "Main", UnmatchedCloseEventGuardian.END_OF_DAY, 15_000L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 20_000L) } returns events

            val result = wrapper().getForegroundStatsByTimestamps(0L, 20_000L)

            assertThat(result).containsExactly(
                ComponentForegroundStat(1_000L, 4_000L, "com.a"),
                ComponentForegroundStat(5_000L, 9_000L, "com.b"),
                ComponentForegroundStat(10_000L, 15_000L, "com.c")
            ).inOrder()
        }

        @Test
        fun `rejects invalid query windows and null UsageEvents or runningAppProcesses`() {
            assertThat(wrapper().getForegroundStatsByTimestamps(5_000L, 5_000L)).isEmpty()
            assertThat(wrapper().getForegroundStatsByTimestamps(6_000L, 5_000L)).isEmpty()

            every { mockUsageStatsManager.queryEvents(any(), any()) } returns null
            every { mockActivityManager.runningAppProcesses } returns null
            fakeNowMs = 5_000L

            assertThat(wrapper().getForegroundStatsByTimestamps(0L, 5_000L)).isEmpty()
        }

        @Test
        fun `skips events with null packageName or null className without crashing`() {
            val events = mockUsageEvents(
                listOf(
                    EventData(null, "Main", UsageEvents.Event.ACTIVITY_RESUMED, 1_000L),
                    EventData("com.bad", null, UsageEvents.Event.ACTIVITY_RESUMED, 1_500L),
                    EventData("com.good", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 2_000L),
                    EventData("android", null, UsageEvents.Event.DEVICE_SHUTDOWN, 5_000L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 10_000L) } returns events

            val result = wrapper().getForegroundStatsByTimestamps(0L, 10_000L)

            assertThat(result).containsExactly(ComponentForegroundStat(2_000L, 5_000L, "com.good"))
        }

        @Test
        fun `filters out zero-duration, negative-duration clock jumps, and impossible gt 24h sessions`() {
            val dayMs = 24L * 60 * 60 * 1000
            val events = mockUsageEvents(
                listOf(
                    // Zero-duration
                    EventData("com.zero", "A", UsageEvents.Event.ACTIVITY_RESUMED, 10_000L),
                    EventData("com.zero", "A", UsageEvents.Event.ACTIVITY_PAUSED, 10_000L),
                    // Backward clock jump (end < begin)
                    EventData("com.back", "A", UsageEvents.Event.ACTIVITY_RESUMED, 50_000L),
                    EventData("com.back", "A", UsageEvents.Event.ACTIVITY_PAUSED, 40_000L),
                    // Valid huge 24h exact session
                    EventData("com.exact24h", "A", UsageEvents.Event.ACTIVITY_RESUMED, 100_000L),
                    EventData("com.exact24h", "A", UsageEvents.Event.ACTIVITY_PAUSED, 100_000L + dayMs),
                    // Impossible >24h forward clock jump
                    EventData("com.huge", "A", UsageEvents.Event.ACTIVITY_RESUMED, 100_000L),
                    EventData("com.huge", "A", UsageEvents.Event.ACTIVITY_PAUSED, 100_000L + dayMs + 1L)
                )
            )
            val queryEnd = 200_000L + dayMs
            every { mockUsageStatsManager.queryEvents(0L, queryEnd) } returns events

            val result = wrapper().getForegroundStatsByTimestamps(0L, queryEnd)

            assertThat(result).containsExactly(
                ComponentForegroundStat(100_000L, 100_000L + dayMs, "com.exact24h")
            )
        }

        @Test
        fun `multi-activity same package prevents overlapping double-count`() {
            val events = mockUsageEvents(
                listOf(
                    EventData("com.app", "ActA", UsageEvents.Event.ACTIVITY_RESUMED, 1_000L),
                    EventData("com.app", "ActB", UsageEvents.Event.ACTIVITY_RESUMED, 3_000L),
                    // ActA pauses AFTER ActB already resumed -> ActA should end at ActB's resume (3_000)
                    EventData("com.app", "ActA", UsageEvents.Event.ACTIVITY_PAUSED, 4_000L),
                    EventData("com.app", "ActB", UsageEvents.Event.ACTIVITY_PAUSED, 8_000L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 10_000L) } returns events

            val result = wrapper().getForegroundStatsByTimestamps(0L, 10_000L)

            assertThat(result).containsExactly(
                ComponentForegroundStat(1_000L, 3_000L, "com.app"),
                ComponentForegroundStat(3_000L, 8_000L, "com.app")
            ).inOrder()
        }

        @Test
        fun `duplicate close events do not create phantom open-since-start intervals`() {
            val events = mockUsageEvents(
                listOf(
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 2_000L),
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_PAUSED, 5_000L),
                    // Duplicate close (e.g. ACTIVITY_STOPPED right after ACTIVITY_PAUSED)
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_STOPPED, 5_100L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 10_000L) } returns events

            val result = wrapper().getForegroundStatsByTimestamps(0L, 10_000L)

            assertThat(result).containsExactly(ComponentForegroundStat(2_000L, 5_000L, "com.a"))
        }

        @Test
        fun `duplicate open events keep latest timestamp and close cleanly`() {
            val events = mockUsageEvents(
                listOf(
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 1_000L),
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 2_000L),
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_PAUSED, 6_000L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 10_000L) } returns events

            val result = wrapper().getForegroundStatsByTimestamps(0L, 10_000L)

            assertThat(result).containsExactly(ComponentForegroundStat(2_000L, 6_000L, "com.a"))
        }

        @Test
        fun `DEVICE_SHUTDOWN closes all open apps once per package and DEVICE_STARTUP resets orphans and effectiveStart`() {
            val mainEvents = mockUsageEvents(
                listOf(
                    EventData("com.a", "Act1", UsageEvents.Event.ACTIVITY_RESUMED, 1_000L),
                    EventData("com.a", "Act2", UsageEvents.Event.ACTIVITY_RESUMED, 1_500L),
                    EventData("com.b", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 2_000L),
                    EventData("android", null, UsageEvents.Event.DEVICE_SHUTDOWN, 5_000L),
                    // Event between shutdown and startup with no close -> must be discarded on startup
                    EventData("com.ghost", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 6_000L),
                    EventData("android", null, UsageEvents.Event.DEVICE_STARTUP, 10_000L),
                    // Normal session after reboot
                    EventData("com.c", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 12_000L),
                    EventData("com.c", "Main", UsageEvents.Event.ACTIVITY_PAUSED, 15_000L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 20_000L) } returns mainEvents

            val result = wrapper().getForegroundStatsByTimestamps(0L, 20_000L)

            assertThat(result).containsExactly(
                ComponentForegroundStat(1_000L, 5_000L, "com.a"),
                ComponentForegroundStat(2_000L, 5_000L, "com.b"),
                ComponentForegroundStat(12_000L, 15_000L, "com.c")
            ).inOrder()
        }

        @Test
        fun `orphaned foreground event closes at min(now, end) only for exact matching foreground process`() {
            fakeNowMs = 10_000L
            val fgProc = ActivityManager.RunningAppProcessInfo().apply {
                processName = "com.foo.bar"
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            }
            val fgRemote = ActivityManager.RunningAppProcessInfo().apply {
                processName = "com.active:remote"
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            }
            val bgProc = ActivityManager.RunningAppProcessInfo().apply {
                processName = "com.bg"
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
            }
            every { mockActivityManager.runningAppProcesses } returns listOf(fgProc, fgRemote, bgProc)

            val events = mockUsageEvents(
                listOf(
                    // Substring trap: com.foo MUST NOT match com.foo.bar!
                    EventData("com.foo", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 2_000L),
                    // Exact match to com.foo.bar -> SHOULD close at min(now=10_000, end=12_000) = 10_000
                    EventData("com.foo.bar", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 3_000L),
                    // Colon-suffix process match -> SHOULD close at 10_000
                    EventData("com.active", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 4_000L),
                    // Background process -> dropped as faulty orphan
                    EventData("com.bg", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 5_000L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 12_000L) } returns events

            val result = wrapper().getForegroundStatsByTimestamps(0L, 12_000L)

            assertThat(result).containsExactly(
                ComponentForegroundStat(3_000L, 10_000L, "com.foo.bar"),
                ComponentForegroundStat(4_000L, 10_000L, "com.active")
            )
        }

        @Test
        fun `processMatchesPackage enforces exact package or colon-suffix match`() {
            assertThat(EventLogWrapper.processMatchesPackage("com.foo", "com.foo")).isTrue()
            assertThat(EventLogWrapper.processMatchesPackage("com.foo:remote", "com.foo")).isTrue()
            assertThat(EventLogWrapper.processMatchesPackage("com.foo.bar", "com.foo")).isFalse()
            assertThat(EventLogWrapper.processMatchesPackage("my.com.foo", "com.foo")).isFalse()
        }

        @Test
        fun `empty event log attributes full window to launchable foreground process`() {
            fakeNowMs = 10_000L
            val fgProc = ActivityManager.RunningAppProcessInfo().apply {
                processName = "com.reader"
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            }
            val sysProc = ActivityManager.RunningAppProcessInfo().apply {
                processName = "com.android.systemui"
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            }
            every { mockActivityManager.runningAppProcesses } returns listOf(fgProc, sysProc)
            every { mockPackageManager.getLaunchIntentForPackage("com.reader") } returns mockk<Intent>()
            every { mockPackageManager.getLaunchIntentForPackage("com.android.systemui") } returns null
            every { mockUsageStatsManager.queryEvents(1_000L, 11_000L) } returns mockUsageEvents(emptyList())

            val result = wrapper().getForegroundStatsByTimestamps(1_000L, 11_000L)

            assertThat(result).containsExactly(ComponentForegroundStat(1_000L, 10_000L, "com.reader"))
        }

        @Test
        fun `aggregateForegroundStats splits midnight, year-end 2027-to-2028, and DST spring-forward and fall-back accurately`() {
            val utc = ZoneOffset.UTC
            val dec31 = LocalDate.of(2027, 12, 31)
            val jan1 = LocalDate.of(2028, 1, 1)
            val startYearEnd = dec31.atTime(23, 50).atZone(utc).toInstant().toEpochMilli()
            val endYearEnd = jan1.atTime(0, 20).atZone(utc).toInstant().toEpochMilli()

            val consumer = LastUsedConsumer()
            val yearStats = wrapper().aggregateForegroundStats(
                listOf(ComponentForegroundStat(startYearEnd, endYearEnd, "com.year")),
                consumer,
                utc
            ).associateBy { it.day to it.applicationId }

            assertThat(yearStats[dec31.toEpochDay() to "com.year"]?.timeUsed).isEqualTo(10L * 60_000L)
            assertThat(yearStats[jan1.toEpochDay() to "com.year"]?.timeUsed).isEqualTo(20L * 60_000L)
            assertThat(consumer.applicationLastUsedMap["com.year"]).isEqualTo(endYearEnd)

            // DST Spring Forward: 2027-03-14 America/New_York (23-hour day)
            val ny = ZoneId.of("America/New_York")
            val springDay = LocalDate.of(2027, 3, 14)
            val springStart = springDay.atStartOfDay(ny).toInstant().toEpochMilli()
            val springEnd = springDay.plusDays(1).atStartOfDay(ny).toInstant().toEpochMilli()
            assertThat(springEnd - springStart).isEqualTo(23L * 3_600_000L)

            val springAgg = wrapper().aggregateForegroundStats(
                listOf(ComponentForegroundStat(springStart, springEnd, "com.dst")),
                null,
                ny
            )
            assertThat(springAgg).hasSize(1)
            assertThat(springAgg[0].day).isEqualTo(springDay.toEpochDay())
            assertThat(springAgg[0].timeUsed).isEqualTo(23L * 3_600_000L)

            // DST Fall Back: 2027-11-07 America/New_York (25-hour day)
            val fallDay = LocalDate.of(2027, 11, 7)
            val fallStart = fallDay.atStartOfDay(ny).toInstant().toEpochMilli()
            val fallEnd = fallDay.plusDays(1).atStartOfDay(ny).toInstant().toEpochMilli()
            assertThat(fallEnd - fallStart).isEqualTo(25L * 3_600_000L)

            val fallAgg = wrapper().aggregateForegroundStats(
                listOf(ComponentForegroundStat(fallStart, fallEnd, "com.dst")),
                null,
                ny
            )
            assertThat(fallAgg).hasSize(1)
            assertThat(fallAgg[0].day).isEqualTo(fallDay.toEpochDay())
            assertThat(fallAgg[0].timeUsed).isEqualTo(25L * 3_600_000L)
        }
    }

    @Nested
    inner class UnmatchedCloseEventGuardianTests {

        private fun makeEvent(pkg: String?, type: Int, ts: Long): UsageEvents.Event {
            val ev = mockk<UsageEvents.Event>()
            every { ev.packageName } returns pkg
            every { ev.eventType } returns type
            every { ev.timeStamp } returns ts
            return ev
        }

        @Test
        fun `returns true when package was opened within prior 24h and never closed`() {
            val queryStart = 200_000_000L
            val prior = mockUsageEvents(
                listOf(EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_RESUMED, queryStart - 60_000L))
            )
            every {
                mockUsageStatsManager.queryEvents(
                    queryStart - UnmatchedCloseEventGuardian.SCAN_INTERVAL_MS,
                    queryStart
                )
            } returns prior

            val guardian = UnmatchedCloseEventGuardian(mockUsageStatsManager)
            assertThat(guardian.test(makeEvent("com.a", UsageEvents.Event.ACTIVITY_PAUSED, queryStart + 5_000L), queryStart))
                .isTrue()
        }

        @Test
        fun `returns false when prior open was closed by ACTIVITY_PAUSED, ACTIVITY_STOPPED, END_OF_DAY, SHUTDOWN, or STARTUP`() {
            val queryStart = 200_000_000L
            val closeTypes = listOf(
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED,
                UnmatchedCloseEventGuardian.END_OF_DAY,
                UsageEvents.Event.DEVICE_SHUTDOWN,
                UsageEvents.Event.DEVICE_STARTUP
            )
            val guardian = UnmatchedCloseEventGuardian(mockUsageStatsManager)

            for (closeType in closeTypes) {
                val pkgForClose = if (closeType == UsageEvents.Event.DEVICE_SHUTDOWN || closeType == UsageEvents.Event.DEVICE_STARTUP) "android" else "com.a"
                val prior = mockUsageEvents(
                    listOf(
                        EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_RESUMED, queryStart - 60_000L),
                        EventData(pkgForClose, "Main", closeType, queryStart - 10_000L)
                    )
                )
                every { mockUsageStatsManager.queryEvents(any(), eq(queryStart)) } returns prior
                assertThat(guardian.test(makeEvent("com.a", UsageEvents.Event.ACTIVITY_PAUSED, queryStart + 1_000L), queryStart))
                    .isFalse()
            }
        }

        @Test
        fun `ignores exact-timestamp self event at queryStart boundary and handles CONTINUE_PREVIOUS_DAY`() {
            val queryStart = 200_000_000L
            val prior = mockUsageEvents(
                listOf(
                    EventData("com.a", "Main", UnmatchedCloseEventGuardian.CONTINUE_PREVIOUS_DAY, queryStart - 30_000L),
                    // Same timestamp as event being tested -> must NOT cancel itself
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_PAUSED, queryStart)
                )
            )
            every { mockUsageStatsManager.queryEvents(any(), eq(queryStart)) } returns prior

            val guardian = UnmatchedCloseEventGuardian(mockUsageStatsManager)
            assertThat(guardian.test(makeEvent("com.a", UsageEvents.Event.ACTIVITY_PAUSED, queryStart), queryStart))
                .isTrue()
        }

        @Test
        fun `returns false gracefully on null manager, null queryEvents, or null packageName`() {
            assertThat(
                UnmatchedCloseEventGuardian(null).test(makeEvent("com.a", UsageEvents.Event.ACTIVITY_PAUSED, 10_000L), 5_000L)
            ).isFalse()

            every { mockUsageStatsManager.queryEvents(any(), any()) } returns null
            val guardian = UnmatchedCloseEventGuardian(mockUsageStatsManager)
            assertThat(guardian.test(makeEvent("com.a", UsageEvents.Event.ACTIVITY_PAUSED, 10_000L), 5_000L)).isFalse()
            assertThat(guardian.test(makeEvent(null, UsageEvents.Event.ACTIVITY_PAUSED, 10_000L), 5_000L)).isFalse()
        }
    }

    @Nested
    inner class HarmonizeAndLastUsedTests {

        @Test
        fun `harmonize respects strict 30_000ms boundary, sorts unsorted input, filters invalid, and handles overlaps`() {
            val events = listOf(
                ComponentForegroundStat(10_000L, 10_000L, "com.zero"), // filtered
                ComponentForegroundStat(20_000L, 15_000L, "com.neg"),  // filtered
                ComponentForegroundStat(31_999L, 35_000L, "com.a"),    // 29_999ms after [1000,2000] -> merged
                ComponentForegroundStat(1_000L, 2_000L, "com.a"),
                ComponentForegroundStat(65_000L, 70_000L, "com.a"),    // exact 30_000ms after 35_000 -> NOT merged
                ComponentForegroundStat(68_000L, 80_000L, "com.b")     // overlaps [65000,70000] -> aligned to 70_000..80_000
            )

            val result = HarmonizedEventLogWrapper.harmonize(events)

            assertThat(result).containsExactly(
                ComponentForegroundStat(1_000L, 35_000L, "com.a"),
                ComponentForegroundStat(65_000L, 70_000L, "com.a"),
                ComponentForegroundStat(70_000L, 80_000L, "com.b")
            ).inOrder()
        }

        @Test
        fun `LastUsedConsumer is strictly monotonic and never regresses to older timestamp`() {
            val consumer = LastUsedConsumer()
            consumer.accept("com.a", 5_000L)
            consumer.accept("com.a", 2_000L)
            consumer.accept("com.a", 9_000L)
            consumer.accept("com.a", 7_000L)
            consumer.accept("com.b", 1_000L)

            assertThat(consumer.applicationLastUsedMap).containsExactly(
                "com.a", 9_000L,
                "com.b", 1_000L
            )
        }

        @Test
        fun `captureScreenEvents filters only screen and keyguard events and handles null queryEvents`() {
            val events = mockUsageEvents(
                listOf(
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_RESUMED, 1_000L),
                    EventData("android", null, ScreenEvent.SCREEN_ON, 2_000L),
                    EventData("android", null, ScreenEvent.KEYGUARD_HIDDEN, 2_000L),
                    EventData("com.a", "Main", UsageEvents.Event.ACTIVITY_PAUSED, 3_000L),
                    EventData("android", null, ScreenEvent.KEYGUARD_SHOWN, 4_000L),
                    EventData("android", null, ScreenEvent.SCREEN_OFF, 5_000L)
                )
            )
            every { mockUsageStatsManager.queryEvents(0L, 10_000L) } returns events

            val captured = UsageSyncWorker.captureScreenEvents(mockContext, 0L, 10_000L)

            // Note: on pure JVM Build.VERSION.SDK_INT == 0 (< 28), so SCREEN_ON/SCREEN_OFF are always captured;
            // KEYGUARD events require SDK_INT >= 28 (covered on Android/Robolectric).
            assertThat(captured).containsAtLeast(
                ScreenEvent(2_000L, ScreenEvent.SCREEN_ON),
                ScreenEvent(5_000L, ScreenEvent.SCREEN_OFF)
            )
            assertThat(captured.none { it.eventType == UsageEvents.Event.ACTIVITY_RESUMED || it.eventType == UsageEvents.Event.ACTIVITY_PAUSED }).isTrue()

            every { mockUsageStatsManager.queryEvents(any(), any()) } returns null
            assertThat(UsageSyncWorker.captureScreenEvents(mockContext, 0L, 10_000L)).isEmpty()
            assertThat(UsageSyncWorker.captureScreenEvents(mockContext, 10_000L, 10_000L)).isEmpty()
        }
    }
}
