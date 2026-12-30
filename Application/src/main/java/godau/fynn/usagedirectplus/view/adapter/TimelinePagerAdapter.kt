package godau.fynn.usagedirectplus.view.adapter

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.viewpager.widget.PagerAdapter
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.persistence.ComponentForegroundStat
import godau.fynn.usagedirectplus.persistence.ScreenEvent
import godau.fynn.usagedirectplus.persistence.ScreenEventDao
import godau.fynn.usagedirectplus.persistence.UsageInterval
import godau.fynn.usagedirectplus.persistence.UsageIntervalDao
import godau.fynn.usagedirectplus.view.TimelineView
import godau.fynn.usagedirectplus.wrapper.HarmonizedEventLogWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

abstract class BaseTimelinePagerAdapter(
    protected val context: Context,
    private val scope: CoroutineScope,
    private val dayCount: Int
) : PagerAdapter() {

    private val viewPool = ArrayDeque<TimelineView>()
    private val activeJobs = HashMap<TimelineView, Job>()

    override fun getCount(): Int = dayCount
    override fun isViewFromObject(view: View, `object`: Any): Boolean = view === `object`

    override fun instantiateItem(container: ViewGroup, position: Int): Any {
        val view = viewPool.removeFirstOrNull()?.also {
            activeJobs.remove(it)?.cancel()
            it.setData(emptyList())
        } ?: TimelineView(context)
        container.addView(view)

        if (position == count - 1) {
            val now = LocalTime.now()
            view.setShowNowIndicator(true)
            view.setNowMinuteOfDay(now.hour * 60f + now.minute + now.second / 60f)
        } else {
            view.setShowNowIndicator(false)
        }

        val dayOffset = count - 1 - position
        activeJobs[view] = scope.launch(Dispatchers.IO) {
            val segments = loadSegmentsForDayOffset(dayOffset)
            withContext(Dispatchers.Main) { view.setData(segments) }
        }
        return view
    }

    override fun destroyItem(container: ViewGroup, position: Int, `object`: Any) {
        if (`object` is TimelineView) {
            activeJobs.remove(`object`)?.cancel()
            container.removeView(`object`)
            if (viewPool.size < 6) viewPool.addLast(`object`)
        }
    }

    fun clearPool() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        viewPool.clear()
    }

    protected abstract fun loadSegmentsForDayOffset(dayOffset: Int): List<TimelineView.TimelineSegment>
}

class UsageTimelinePagerAdapter(
    context: Context,
    scope: CoroutineScope,
    private val intervalDao: UsageIntervalDao,
    private val colorMap: Map<String, Int>,
    dayCount: Int,
    private val zone: ZoneId = ZoneId.systemDefault()
) : BaseTimelinePagerAdapter(context, scope, dayCount) {

    override fun loadSegmentsForDayOffset(dayOffset: Int): List<TimelineView.TimelineSegment> {
        val date = LocalDate.now(zone).minusDays(dayOffset.toLong())
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return intervalsToSegments(intervalDao.getByTimeRange(dayStart, dayEnd), dayStart, dayEnd, colorMap, DEFAULT_SEGMENT_COLOR, zone)
    }

    companion object {
        internal const val DEFAULT_SEGMENT_COLOR = Color.GRAY

        internal fun intervalsToSegments(
            intervals: List<UsageInterval>,
            dayStart: Long,
            dayEnd: Long,
            colorMap: Map<String, Int>,
            defaultColor: Int = DEFAULT_SEGMENT_COLOR,
            zone: ZoneId = ZoneId.systemDefault()
        ): List<TimelineView.TimelineSegment> {
            val clamped = intervals.mapNotNull { iv ->
                val b = maxOf(iv.beginTime, dayStart)
                val e = minOf(iv.endTime, dayEnd)
                if (e > b) ComponentForegroundStat(b, e, iv.applicationId) else null
            }
            return HarmonizedEventLogWrapper.harmonize(clamped)
                .map { it.toTimelineSegment(dayStart, dayEnd, colorMap, defaultColor, zone) }
        }

        internal fun ComponentForegroundStat.toTimelineSegment(
            dayStart: Long = Long.MIN_VALUE,
            dayEnd: Long = Long.MAX_VALUE,
            colorMap: Map<String, Int>,
            defaultColor: Int = DEFAULT_SEGMENT_COLOR,
            zone: ZoneId = ZoneId.systemDefault()
        ): TimelineView.TimelineSegment {
            val startMin = if (beginTime <= dayStart) 0f else minuteOfDay(beginTime, zone)
            val endMin = if (endTime >= dayEnd) 1440f else minuteOfDay(endTime, zone)
            return TimelineView.TimelineSegment(startMin, maxOf(startMin, endMin), colorMap[packageName] ?: defaultColor)
        }

        private fun minuteOfDay(epochMs: Long, zone: ZoneId): Float {
            val t = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime()
            return t.hour * 60f + t.minute + t.second / 60f
        }
    }
}

class UnlockTimelinePagerAdapter(
    context: Context,
    scope: CoroutineScope,
    private val screenEventDao: ScreenEventDao,
    dayCount: Int,
    private val zone: ZoneId = ZoneId.systemDefault()
) : BaseTimelinePagerAdapter(context, scope, dayCount) {

    private val accentColor = ContextCompat.getColor(context, R.color.accent)

    override fun loadSegmentsForDayOffset(dayOffset: Int): List<TimelineView.TimelineSegment> {
        val date = LocalDate.now(zone).minusDays(dayOffset.toLong())
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        val endMinute = if (dayOffset == 0) LocalTime.now(zone).toSecondOfDay() / 60f else 1440f
        return toUnlockSegments(screenEventDao.getKeyguardEvents(dayStart, dayEnd), accentColor, zone, endMinute)
    }

    companion object {
        internal fun toUnlockSegments(
            events: List<ScreenEvent>,
            accentColor: Int,
            zone: ZoneId = ZoneId.systemDefault(),
            endMinute: Float = 1440f
        ): List<TimelineView.TimelineSegment> {
            if (events.isEmpty()) return emptyList()
            val segments = ArrayList<TimelineView.TimelineSegment>()
            var unlockStart: Float? = null
            var stateKnown = false
            for (event in events) {
                val t = Instant.ofEpochMilli(event.timestamp).atZone(zone).toLocalTime()
                val minute = t.hour * 60f + t.minute + t.second / 60f
                when (event.eventType) {
                    ScreenEvent.KEYGUARD_HIDDEN -> { if (unlockStart == null) unlockStart = minute; stateKnown = true }
                    ScreenEvent.KEYGUARD_SHOWN -> {
                        if (unlockStart != null) {
                            segments.add(TimelineView.TimelineSegment(unlockStart, maxOf(unlockStart, minute), accentColor))
                            unlockStart = null
                        } else if (!stateKnown) {
                            segments.add(TimelineView.TimelineSegment(0f, minute, accentColor))
                        }
                        stateKnown = true
                    }
                }
            }
            if (unlockStart != null) segments.add(TimelineView.TimelineSegment(unlockStart, maxOf(unlockStart, endMinute), accentColor))
            return segments
        }
    }
}
