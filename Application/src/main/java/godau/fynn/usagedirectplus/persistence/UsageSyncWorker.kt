package godau.fynn.usagedirectplus.persistence

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import godau.fynn.usagedirectplus.wrapper.EventLogWrapper
import godau.fynn.usagedirectplus.wrapper.LastUsedConsumer
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

sealed class SyncResult {
    data class Success(val intervalsSaved: Int, val screenEventsSaved: Int) : SyncResult()
    data class Skipped(val reason: String) : SyncResult()
    object PermissionDenied : SyncResult()
    data class Failure(val error: Throwable) : SyncResult()
}

class UsageSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        when (val outcome = sync(applicationContext)) {
            is SyncResult.Success, SyncResult.PermissionDenied -> Result.success()
            is SyncResult.Skipped -> Result.retry()
            is SyncResult.Failure -> {
                Log.e(TAG, "Usage sync failed, will retry", outcome.error)
                Result.retry()
            }
        }
    }

    companion object {
        private const val TAG = "UsageSyncWorker"
        const val WORK_NAME = "usage_sync"
        const val SYNC_INTERVAL_HOURS = 3L
        internal const val OVERLAP_LOOKBACK_MS = 5L * 60 * 1000
        internal const val MAX_LOOKBACK_DAYS = 10L

        const val PREF_LAST_WRITE = "lastWrite"
        const val PREF_LAST_SYNC_TIME = "last_sync_time"
        const val PREF_LAST_SYNC_STATUS = "last_sync_status"

        @JvmStatic
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UsageSyncWorker>(SYNC_INTERVAL_HOURS, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        @JvmStatic
        fun sync(
            context: Context,
            eventLogWrapper: EventLogWrapper = EventLogWrapper(context),
            nowMs: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault()
        ): SyncResult {
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(HistoryDatabase.DATABASE_NAME, Context.MODE_PRIVATE)

            val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
            if (userManager != null && !userManager.isUserUnlocked) {
                prefs.edit().putString(PREF_LAST_SYNC_STATUS, "Skipped: device locked").apply()
                return SyncResult.Skipped("Device locked")
            }

            if (!UsageStatsManagerWrapper.isPermissionGranted(appContext)) {
                prefs.edit().putString(PREF_LAST_SYNC_STATUS, "Usage Access permission revoked").apply()
                DatabaseExporter.notifyHealthAlert(
                    appContext,
                    "UsageDirectPlus: Permission Required",
                    "Usage Access permission was revoked. Re-grant it to resume screen-time logging."
                )
                return SyncResult.PermissionDenied
            }

            return try {
                val db = HistoryDatabase.get(appContext)
                val usageStatsDao = db.getUsageStatsDao()
                val intervalDao = db.getUsageIntervalDao()

                val todayEpochDay = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toEpochDay()
                val minAllowedDay = todayEpochDay - MAX_LOOKBACK_DAYS
                val minAllowedStartMs = LocalDate.ofEpochDay(minAllowedDay).atStartOfDay(zone).toInstant().toEpochMilli()

                val rawSince = prefs.getLong(PREF_LAST_WRITE, 0L)
                val effectiveSince = if (rawSince <= 0L) minAllowedStartMs
                else maxOf(minAllowedStartMs, rawSince - OVERLAP_LOOKBACK_MS).coerceAtMost(nowMs)

                val sinceEpochDay = Instant.ofEpochMilli(effectiveSince).atZone(zone).toLocalDate().toEpochDay()
                val startDay = maxOf(minAllowedDay, sinceEpochDay)

                val consumer = LastUsedConsumer()
                var totalIntervals = 0

                for (epochDay in startDay..todayEpochDay) {
                    val date = LocalDate.ofEpochDay(epochDay)
                    val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                    val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val queryStart = if (epochDay == sinceEpochDay) maxOf(dayStart, effectiveSince) else dayStart
                    val queryEnd = minOf(dayEnd, nowMs)

                    if (queryEnd > queryStart) {
                        val intervals = eventLogWrapper.getForegroundStatsByTimestamps(queryStart, queryEnd)
                            .mapNotNull { s ->
                                if (s.endTime > s.beginTime) {
                                    consumer.accept(s.packageName, s.endTime)
                                    UsageInterval(s.beginTime, s.endTime, s.packageName)
                                } else null
                            }
                        if (intervals.isNotEmpty()) {
                            intervalDao.insertNonOverlapping(intervals)
                            totalIntervals += intervals.size
                        }
                    }
                    usageStatsDao.replaceFromIntervals(epochDay, intervalDao.getByTimeRange(dayStart, dayEnd), zone)
                }

                val screenEvents = captureScreenEvents(appContext, effectiveSince, nowMs)
                if (screenEvents.isNotEmpty()) db.getScreenEventDao().insert(screenEvents)
                if (consumer.applicationLastUsedMap.isNotEmpty()) db.getLastUsedDao().insert(consumer.applicationLastUsedMap)

                prefs.edit()
                    .putLong(PREF_LAST_WRITE, nowMs)
                    .putLong(PREF_LAST_SYNC_TIME, nowMs)
                    .putString(PREF_LAST_SYNC_STATUS, "OK")
                    .apply()

                SyncResult.Success(totalIntervals, screenEvents.size)
            } catch (t: Throwable) {
                Log.e(TAG, "Sync failed; preserving lastWrite", t)
                prefs.edit().putString(PREF_LAST_SYNC_STATUS, "Error: ${t.message ?: t.javaClass.simpleName}").apply()
                SyncResult.Failure(t)
            }
        }

        internal fun captureScreenEvents(context: Context, since: Long, nowMs: Long): List<ScreenEvent> {
            if (nowMs <= since) return emptyList()
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return emptyList()
            val events = usm.queryEvents(since, nowMs) ?: return emptyList()
            val result = ArrayList<ScreenEvent>()
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val t = event.eventType
                if (t == ScreenEvent.SCREEN_ON || t == ScreenEvent.SCREEN_OFF ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        (t == ScreenEvent.KEYGUARD_SHOWN || t == ScreenEvent.KEYGUARD_HIDDEN))
                ) {
                    result.add(ScreenEvent(event.timeStamp, t))
                }
            }
            return result
        }
    }
}
