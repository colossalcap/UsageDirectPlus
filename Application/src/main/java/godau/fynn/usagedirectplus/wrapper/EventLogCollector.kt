package godau.fynn.usagedirectplus.wrapper

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import godau.fynn.usagedirectplus.persistence.ComponentForegroundStat
import godau.fynn.usagedirectplus.persistence.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.UsageInterval
import godau.fynn.usagedirectplus.persistence.joinOverlapping
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.function.BiConsumer
import kotlin.math.abs

open class UsageStatsManagerWrapper(protected val context: Context) {
    protected val usageStatsManager: UsageStatsManager? =
        context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager

    fun isPermissionGranted(): Boolean = isPermissionGranted(context)

    companion object {
        @JvmStatic
        fun aggregateSimpleUsageStats(usageStats: List<SimpleUsageStat>): Long = usageStats.sumOf { it.timeUsed }

        @JvmStatic
        fun isPermissionGranted(context: Context): Boolean {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }
}

class LastUsedConsumer : BiConsumer<String, Long> {
    val applicationLastUsedMap: MutableMap<String, Long> = HashMap()

    override fun accept(applicationId: String, endTime: Long) {
        val current = applicationLastUsedMap[applicationId]
        if (current == null || endTime > current) applicationLastUsedMap[applicationId] = endTime
    }
}

open class EventLogWrapper(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis
) : UsageStatsManagerWrapper(context) {

    /** Foreground sessions between [start] and [end], cut off at both ends of that window. */
    open fun getForegroundStatsByTimestamps(start: Long, end: Long): List<ComponentForegroundStat> =
        getSessions(start, end).map { it.copy(beginTime = maxOf(it.beginTime, start), endTime = minOf(it.endTime, end)) }

    /**
     * Foreground sessions that overlap the window from [start] to [end], with their real begin and end times.
     *
     * An event log query only returns events inside its range, so a session that is open at either edge
     * would lose its begin or its end. The query is therefore widened by the longest session allowed.
     */
    open fun getSessions(start: Long, end: Long): List<ComponentForegroundStat> {
        if (end <= start) return emptyList()
        val now = clock()
        val queryStart = (start - MAX_SESSION_DURATION_MS).coerceAtLeast(0L)
        val queryEnd = minOf(end + MAX_SESSION_DURATION_MS, now)
        if (queryEnd <= queryStart) return emptyList()

        val foregroundProcesses = if (end >= now - 1500L) getForegroundProcesses() else emptyList()
        val events = usageStatsManager?.queryEvents(queryStart, queryEnd) ?: return emptyList()
        val openSince = LinkedHashMap<AppClass, Long>()
        val sessions = ArrayList<UsageInterval>()
        val event = UsageEvents.Event()

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED, CONTINUE_PREVIOUS_DAY -> {
                    openSince[AppClass(event.packageName ?: continue, event.className ?: continue)] = event.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED, END_OF_DAY -> {
                    val pkg = event.packageName ?: continue
                    val begin = openSince.remove(AppClass(pkg, event.className ?: continue)) ?: continue
                    // Another activity of the same app may already have taken over
                    val takenOverAt = openSince.filter { it.key.packageName == pkg && it.value > begin }.values.minOrNull()
                    addIfValid(sessions, begin, takenOverAt ?: event.timeStamp, pkg)
                }
                UsageEvents.Event.DEVICE_SHUTDOWN -> {
                    openSince.entries.groupBy({ it.key.packageName }, { it.value })
                        .forEach { (pkg, begins) -> addIfValid(sessions, begins.min(), event.timeStamp, pkg) }
                    openSince.clear()
                }
                // Anything still open was cut off by the restart at an unknown time
                UsageEvents.Event.DEVICE_STARTUP -> openSince.clear()
            }
        }

        // An app that is still open has no close event yet. Android only reveals this app's own processes.
        openSince.entries.groupBy({ it.key.packageName }, { it.value })
            .filterKeys { pkg -> foregroundProcesses.any { processMatchesPackage(it, pkg) } }
            .forEach { (pkg, begins) -> addIfValid(sessions, begins.max(), minOf(now, end), pkg) }

        return sessions.groupBy { it.applicationId }.values
            .flatMap(::joinOverlapping)
            .filter { it.beginTime < end && it.endTime > start }
            .sortedBy { it.beginTime }
            .map { ComponentForegroundStat(it.beginTime, it.endTime, it.applicationId) }
    }

    private fun getForegroundProcesses(): List<String> =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
            ?.runningAppProcesses.orEmpty()
            .filter {
                it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
                    it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            }
            .mapNotNull { it.processName }

    fun getForegroundStatsByRelativeDay(offset: Int, zone: ZoneId = ZoneId.systemDefault()): List<ComponentForegroundStat> =
        getForegroundStatsByDay(LocalDate.now(zone).minusDays(offset.toLong()).toEpochDay(), zone)

    fun getForegroundStatsByDay(day: Long, zone: ZoneId = ZoneId.systemDefault()): List<ComponentForegroundStat> {
        val date = LocalDate.ofEpochDay(day)
        return getForegroundStatsByTimestamps(
            date.atStartOfDay(zone).toInstant().toEpochMilli(),
            date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        )
    }

    fun aggregateForegroundStats(
        foregroundStats: List<ComponentForegroundStat>,
        endConsumer: BiConsumer<String, Long>? = null,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<SimpleUsageStat> {
        if (foregroundStats.isEmpty()) return emptyList()
        val totals = LinkedHashMap<Pair<Long, String>, Long>()
        for (stat in foregroundStats) {
            if (stat.endTime <= stat.beginTime) continue
            endConsumer?.accept(stat.packageName, stat.endTime)
            var cursor = stat.beginTime
            while (cursor < stat.endTime) {
                val date = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
                val nextDayStart = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val sliceEnd = minOf(stat.endTime, nextDayStart)
                if (sliceEnd > cursor) {
                    val key = date.toEpochDay() to stat.packageName
                    totals[key] = (totals[key] ?: 0L) + (sliceEnd - cursor)
                }
                cursor = sliceEnd
            }
        }
        return totals.map { (k, total) -> SimpleUsageStat(k.first, total, k.second) }
    }

    private data class AppClass(val packageName: String, val className: String)

    companion object {
        internal const val MAX_SESSION_DURATION_MS = 24L * 60 * 60 * 1000

        // Hidden constants of UsageEvents.Event
        internal const val END_OF_DAY = 3
        internal const val CONTINUE_PREVIOUS_DAY = 4

        internal fun processMatchesPackage(processName: String, packageName: String): Boolean =
            processName == packageName || processName.startsWith("$packageName:")

        private fun addIfValid(target: MutableList<UsageInterval>, begin: Long, end: Long, pkg: String) {
            if (end - begin in 1..MAX_SESSION_DURATION_MS) target.add(UsageInterval(begin, end, pkg))
        }
    }
}

class HarmonizedEventLogWrapper(context: Context) : EventLogWrapper(context) {
    override fun getForegroundStatsByTimestamps(start: Long, end: Long): List<ComponentForegroundStat> =
        harmonize(super.getForegroundStatsByTimestamps(start, end))

    companion object {
        internal const val HARMONY_INTERVAL = 30_000L

        internal fun harmonize(eventList: List<ComponentForegroundStat>): List<ComponentForegroundStat> {
            val valid = eventList.filter { it.endTime > it.beginTime }.sortedBy { it.beginTime }
            if (valid.size <= 1) return valid
            val result = ArrayList<ComponentForegroundStat>(valid.size)
            var pending = valid[0]
            for (i in 1 until valid.size) {
                var current = valid[i]
                val gap = abs(current.beginTime - pending.endTime)
                if (current.packageName == pending.packageName && gap < HARMONY_INTERVAL) {
                    pending = ComponentForegroundStat(minOf(pending.beginTime, current.beginTime), maxOf(pending.endTime, current.endTime), current.packageName)
                } else {
                    if (gap < HARMONY_INTERVAL && pending.endTime < current.endTime) {
                        current = ComponentForegroundStat(pending.endTime, current.endTime, current.packageName)
                    }
                    result.add(pending)
                    pending = current
                }
            }
            result.add(pending)
            return result
        }
    }
}
