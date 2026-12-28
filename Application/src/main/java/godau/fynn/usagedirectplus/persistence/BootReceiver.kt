package godau.fynn.usagedirectplus.persistence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action !in HANDLED_ACTIONS) return
        val appContext = context.applicationContext
        UsageSyncWorker.schedule(appContext)
        val prefs = appContext.getSharedPreferences(HistoryDatabase.DATABASE_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(DatabaseExportWorker.PREF_EXPORT_ENABLED, false)
        if (enabled && !prefs.getString(DatabaseExportWorker.PREF_EXPORT_URI, null).isNullOrBlank()) {
            DatabaseExportWorker.schedule(appContext, prefs.getLong(DatabaseExportWorker.PREF_EXPORT_INTERVAL_HOURS, 24L))
        }
    }

    companion object {
        private val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED
        )
    }
}
