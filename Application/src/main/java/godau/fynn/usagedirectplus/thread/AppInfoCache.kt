package godau.fynn.usagedirectplus.thread

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

object AppInfoCache {
    private const val TAG = "AppInfoCache"

    val iconMap: MutableMap<String, Drawable> = ConcurrentHashMap()
    val nameMap: MutableMap<String, String> = ConcurrentHashMap()

    suspend fun loadMissing(
        context: Context,
        applicationIds: List<String>,
        onLoaded: (index: Int, applicationId: String) -> Unit
    ) {
        val pm = context.applicationContext.packageManager
        for (index in applicationIds.indices) {
            coroutineContext.ensureActive()
            val pkg = applicationIds[index]
            val loaded = withContext(Dispatchers.IO) {
                try {
                    if (!iconMap.containsKey(pkg)) {
                        iconMap[pkg] = pm.getApplicationIcon(pkg)
                    }
                    if (!nameMap.containsKey(pkg)) {
                        val info = pm.getApplicationInfo(pkg, 0)
                        nameMap[pkg] = pm.getApplicationLabel(info).toString()
                    }
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    Log.i(TAG, "App info not found for $pkg")
                    false
                }
            }
            if (loaded) {
                withContext(Dispatchers.Main) {
                    onLoaded(index, pkg)
                }
            }
        }
    }
}
