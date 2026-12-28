package godau.fynn.usagedirectplus.view.adapter

import android.graphics.Color
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.persistence.ComponentForegroundStat
import godau.fynn.usagedirectplus.persistence.UsageInterval
import godau.fynn.usagedirectplus.view.adapter.UsageTimelinePagerAdapter.Companion.intervalsToSegments
import godau.fynn.usagedirectplus.view.adapter.UsageTimelinePagerAdapter.Companion.toTimelineSegment
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

class TimelineSegmentConversionTest {

    private val zone = ZoneOffset.UTC
    private val day = LocalDate.of(2027, 6, 15)
    private val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    private fun millisForTime(hour: Int, minute: Int, second: Int = 0): Long =
        day.atTime(LocalTime.of(hour, minute, second)).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `converts timestamps to correct minute of day`() {
        val stat = ComponentForegroundStat(millisForTime(14, 30, 0), millisForTime(15, 0, 0), "com.example")
        val segment = stat.toTimelineSegment(dayStart, dayEnd, mapOf("com.example" to Color.RED), Color.GRAY, zone)

        assertThat(segment.startMinuteOfDay).isEqualTo(14 * 60f + 30f)
        assertThat(segment.endMinuteOfDay).isEqualTo(15 * 60f)
        assertThat(segment.color).isEqualTo(Color.RED)
    }

    @Test
    fun `uses default color when package not in map`() {
        val stat = ComponentForegroundStat(millisForTime(10, 0), millisForTime(10, 30), "com.unknown")
        val segment = stat.toTimelineSegment(dayStart, dayEnd, mapOf("com.other" to Color.BLUE), Color.GRAY, zone)

        assertThat(segment.color).isEqualTo(Color.GRAY)
    }

    @Test
    fun `midnight start produces minute 0`() {
        val stat = ComponentForegroundStat(millisForTime(0, 0, 0), millisForTime(0, 5, 0), "com.example")
        val segment = stat.toTimelineSegment(dayStart, dayEnd, emptyMap(), Color.GRAY, zone)

        assertThat(segment.startMinuteOfDay).isEqualTo(0f)
        assertThat(segment.endMinuteOfDay).isEqualTo(5f)
    }

    @Test
    fun `late evening produces correct minutes`() {
        val stat = ComponentForegroundStat(millisForTime(23, 45, 0), millisForTime(23, 59, 30), "com.example")
        val segment = stat.toTimelineSegment(dayStart, dayEnd, emptyMap(), Color.GRAY, zone)

        assertThat(segment.startMinuteOfDay).isEqualTo(23 * 60f + 45f)
        assertThat(segment.endMinuteOfDay).isEqualTo(23 * 60f + 59f + 30f / 60f)
    }

    @Test
    fun `seconds contribute fractional minutes`() {
        val stat = ComponentForegroundStat(millisForTime(12, 0, 30), millisForTime(12, 1, 0), "com.example")
        val segment = stat.toTimelineSegment(dayStart, dayEnd, emptyMap(), Color.GRAY, zone)

        assertThat(segment.startMinuteOfDay).isEqualTo(720.5f)
        assertThat(segment.endMinuteOfDay).isEqualTo(721f)
    }

    @Test
    fun `intervalsToSegments clamps midnight-spanning intervals cleanly to 0 and 1440`() {
        val prevDayLate = day.minusDays(1).atTime(23, 50).atZone(zone).toInstant().toEpochMilli()
        val earlyMorning = millisForTime(0, 15)
        val lateNight = millisForTime(23, 45)
        val nextDayEarly = day.plusDays(1).atTime(0, 20).atZone(zone).toInstant().toEpochMilli()

        val segments = intervalsToSegments(
            listOf(
                UsageInterval(prevDayLate, earlyMorning, "com.a"),
                UsageInterval(lateNight, nextDayEarly, "com.b")
            ),
            dayStart,
            dayEnd,
            mapOf("com.a" to Color.RED, "com.b" to Color.BLUE),
            Color.GRAY,
            zone
        )

        assertThat(segments).hasSize(2)
        assertThat(segments[0].startMinuteOfDay).isEqualTo(0f)
        assertThat(segments[0].endMinuteOfDay).isEqualTo(15f)
        assertThat(segments[1].startMinuteOfDay).isEqualTo(23 * 60f + 45f)
        assertThat(segments[1].endMinuteOfDay).isEqualTo(1440f)
    }
}
