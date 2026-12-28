package godau.fynn.usagedirectplus.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.widget.RemoteViews
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.wrapper.EventLogWrapper
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class TimeTodayWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        updateAsync(context, appWidgetManager, appWidgetIds)

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        updateAsync(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    private fun updateAsync(context: Context, appWidgetManager: AppWidgetManager, widgetIds: IntArray) {
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val timeToday = getTimeToday(appContext)
                for (id in widgetIds) renderWidget(appContext, appWidgetManager, id, timeToday)
            } finally {
                pending?.finish()
            }
        }
    }

    private fun renderWidget(context: Context, manager: AppWidgetManager, widgetId: Int, timeToday: Long) {
        val views = RemoteViews(context.packageName, R.layout.widget_time_today)
        val opts = manager.getAppWidgetOptions(widgetId)
        val width = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
        val textSize = ((opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) - 44).toFloat() / 2f).coerceAtLeast(8f)
        val ratio = width / textSize
        val secs = (timeToday / 1000L).coerceAtLeast(0L)

        val text = when {
            ratio < 1.75f || width < 100 -> (secs / 3600L).toString()
            ratio < 2.75f -> context.getString(R.string.widget_today_hour_french, secs / 3600L)
            ratio < 4.5f -> context.getString(R.string.widget_today_minute, secs / 3600L, (secs / 60L) % 60L)
            else -> context.getString(R.string.widget_today_second, secs / 3600L, (secs / 60L) % 60L, secs % 60L)
        }
        views.setTextViewTextSize(R.id.widget_text, TypedValue.COMPLEX_UNIT_DIP, textSize)
        views.setTextViewText(R.id.widget_text, text)

        val refresh = Intent(context, TimeTodayWidgetProvider::class.java).apply {
            action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(widgetId))
        }
        views.setOnClickPendingIntent(R.id.widget_layout, PendingIntent.getBroadcast(context, widgetId, refresh, PendingIntent.FLAG_IMMUTABLE))
        manager.updateAppWidget(widgetId, views)
    }

    companion object {
        private fun getTimeToday(context: Context): Long {
            if (!UsageStatsManagerWrapper.isPermissionGranted(context)) return 0L
            val wrapper = EventLogWrapper(context)
            return UsageStatsManagerWrapper.aggregateSimpleUsageStats(
                wrapper.aggregateForegroundStats(wrapper.getForegroundStatsByRelativeDay(0), null)
            )
        }
    }
}
