package godau.fynn.usagedirectplus.wrapper

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import godau.fynn.usagedirectplus.persistence.ComponentForegroundStat
import godau.fynn.usagedirectplus.persistence.SimpleUsageStat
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

class UnmatchedCloseEventGuardian internal constructor(private val usageStatsManager: UsageStatsManager?) {
    fun test(event: UsageEvents.Event, queryStart: Long): Boolean {
        val pkg = event.packageName ?: return false
        val events = usageStatsManager?.queryEvents((queryStart - SCAN_INTERVAL_MS).coerceAtLeast(0L), queryStart) ?: return false
        val e = UsageEvents.Event()
        var open = false
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.DEVICE_STARTUP, UsageEvents.Event.DEVICE_SHUTDOWN -> open = false
                else -> if (pkg == e.packageName) when (e.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED, CONTINUE_PREVIOUS_DAY -> open = true
                    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED, END_OF_DAY ->
                        if (e.timeStamp != event.timeStamp) open = false
                }
            }
        }
        return open
    }

    companion object {
        internal const val SCAN_INTERVAL_MS = 24L * 60 * 60 * 1000
        internal const val END_OF_DAY = 3
        internal const val CONTINUE_PREVIOUS_DAY = 4
    }
}

open class EventLogWrapper(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis
) : UsageStatsManagerWrapper(context) {

    private val guardian = UnmatchedCloseEventGuardian(usageStatsManager)

    open fun getForegroundStatsByTimestamps(start: Long, end: Long): List<ComponentForegroundStat> {
        if (end <= start) return emptyList()
        var effectiveStart = start
        val now = clock()

        val foregroundProcesses = if (end >= now - 1500L) {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                ?.runningAppProcesses.orEmpty()
                .filter {
                    it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
                        it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                }
                .mapNotNull { it.processName }
        } else emptyList()

        val events = usageStatsManager?.queryEvents(start, end) ?: return emptyList()
        val moveToForegroundMap = LinkedHashMap<AppClass, Long?>()
        val stats = ArrayList<ComponentForegroundStat>()
        val event = UsageEvents.Event()

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED, UnmatchedCloseEventGuardian.CONTINUE_PREVIOUS_DAY -> {
                    val pkg = event.packageName ?: continue
                    val cls = event.className ?: continue
                    moveToForegroundMap[AppClass(pkg, cls)] = event.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED, UnmatchedCloseEventGuardian.END_OF_DAY -> {
                    val pkg = event.packageName ?: continue
                    val cls = event.className ?: continue
                    val key = AppClass(pkg, cls)
                    val beginTime = when {
                        moveToForegroundMap[key] != null -> moveToForegroundMap[key]!!.also { moveToForegroundMap[key] = null }
                        moveToForegroundMap.keys.none { it.packageName == pkg } && guardian.test(event, effectiveStart) -> effectiveStart
                        else -> continue
                    }
                    val otherOpenMin = moveToForegroundMap.entries.asSequence()
                        .filter { it.key.packageName == pkg && it.value != null }.mapNotNull { it.value }.minOrNull()
                    addIfValid(stats, beginTime, minOf(otherOpenMin ?: event.timeStamp, end), pkg)
                }
                UsageEvents.Event.DEVICE_SHUTDOWN -> {
                    val shutdownTs = minOf(event.timeStamp, end)
                    val closed = HashSet<String>()
                    for ((key, beginTime) in moveToForegroundMap.entries.filter { it.value != null }.toList()) {
                        if (beginTime == null || !closed.add(key.packageName)) continue
                        addIfValid(stats, beginTime, shutdownTs, key.packageName)
                        moveToForegroundMap.keys.filter { it.packageName == key.packageName }.forEach { moveToForegroundMap[it] = null }
                    }
                }
                UsageEvents.Event.DEVICE_STARTUP -> {
                    moveToForegroundMap.keys.forEach { moveToForegroundMap[it] = null }
                    effectiveStart = event.timeStamp
                }
            }
        }

        val cappedEnd = minOf(now, end)
        for ((key, beginTime) in moveToForegroundMap) {
            if (beginTime != null && foregroundProcesses.any { processMatchesPackage(it, key.packageName) }) {
                addIfValid(stats, beginTime, cappedEnd, key.packageName)
            }
        }
        if (moveToForegroundMap.isEmpty()) {
            val pm = context.packageManager
            for (proc in foregroundProcesses) {
                if (pm.getLaunchIntentForPackage(proc) != null) addIfValid(stats, effectiveStart, cappedEnd, proc)
            }
        }
        return stats
    }

    fun getForegroundStatsByRelativeDay(offset: Int, zone: ZoneId = ZoneId.systemDefault()): List<ComponentForegroundStat> =
        getForegroundStatsByDay(LocalDate.now(zone).minusDays(offset.toLong()).toEpochDay(), zone)

    fun getForegroundStatsByDay(day: Long, zone: ZoneId = ZoneId.systemDefault()): List<ComponentForegroundStat> {
        val date = LocalDate.ofEpochDay(day)
        return getForegroundStatsByTimestamps(
            date.atStartOfDay(zone).toInstant().toEpochMilli(),
            date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        )
    }

    fun getForegroundStatsByPartialDay(start: Long, zone: ZoneId = ZoneId.systemDefault()): List<ComponentForegroundStat> {
        val end = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return getForegroundStatsByTimestamps(start, end)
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

        internal fun processMatchesPackage(processName: String, packageName: String): Boolean =
            processName == packageName || processName.startsWith("$packageName:")

        private fun addIfValid(target: MutableList<ComponentForegroundStat>, begin: Long, end: Long, pkg: String) {
            if (end - begin in 1..MAX_SESSION_DURATION_MS) target.add(ComponentForegroundStat(begin, end, pkg))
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
