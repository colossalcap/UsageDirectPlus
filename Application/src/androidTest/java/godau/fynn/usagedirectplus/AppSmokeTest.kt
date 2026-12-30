package godau.fynn.usagedirectplus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import androidx.viewpager.widget.ViewPager
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import godau.fynn.usagedirectplus.activity.ChartSelectionFragment
import godau.fynn.usagedirectplus.activity.ChartsActivity
import godau.fynn.usagedirectplus.activity.ColorActivity
import godau.fynn.usagedirectplus.activity.ExportSettingsActivity
import godau.fynn.usagedirectplus.activity.SourceAppUsageStatisticsActivity
import godau.fynn.usagedirectplus.persistence.DatabaseExporter
import godau.fynn.usagedirectplus.persistence.DatabaseImporter
import godau.fynn.usagedirectplus.persistence.SyncResult
import godau.fynn.usagedirectplus.persistence.UsageSyncWorker
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opens every screen on a real Android system and takes a backup there and back. */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun grantUsageAccess() {
        shell("appops set ${context.packageName} android:get_usage_stats allow")
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
    }

    private fun shell(command: String) {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    private fun <A : Activity> ActivityScenario<A>.waitUntil(what: String, condition: (A) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        var met = false
        while (!met && SystemClock.uptimeMillis() < deadline) {
            onActivity { met = condition(it) }
            if (!met) SystemClock.sleep(200)
        }
        assertWithMessage(what).that(met).isTrue()
    }

    @Test
    fun mainScreenShowsRecordedDaysAndRefreshesOnReturn() {
        // The first start puts this app itself into the event log, so there is always something to show
        ActivityScenario.launch(SourceAppUsageStatisticsActivity::class.java).use { SystemClock.sleep(3_000) }
        ActivityScenario.launch(SourceAppUsageStatisticsActivity::class.java).use { scenario ->
            scenario.waitUntil("days shown") { (it.findViewById<ViewPager>(R.id.viewpager).adapter?.count ?: 0) > 0 }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            scenario.waitUntil("refresh finished") { it.findViewById<View>(R.id.progress).visibility == View.GONE }
        }
    }

    @Test
    fun everyChartOpens() {
        ActivityScenario.launch(ChartsActivity::class.java).use { scenario ->
            for (chart in ChartSelectionFragment.PROVIDERS) {
                scenario.onActivity {
                    it.supportFragmentManager.beginTransaction().replace(R.id.fragment, chart.fragment, null).commitNow()
                }
                SystemClock.sleep(1_000)
                scenario.onActivity {
                    val shown: Fragment? = it.supportFragmentManager.findFragmentById(R.id.fragment)
                    assertThat(shown).isInstanceOf(chart.fragment)
                }
            }
        }
    }

    @Test
    fun colorAndBackupScreensOpen() {
        ActivityScenario.launch(ColorActivity::class.java).use { SystemClock.sleep(1_000) }
        ActivityScenario.launch(ExportSettingsActivity::class.java).use { scenario ->
            scenario.waitUntil("health card filled") {
                it.findViewById<TextView>(R.id.health_status_text).text.contains("Usage Access: Granted")
            }
        }
    }

    @Test
    fun backupCanBeRestored() {
        assertThat(UsageSyncWorker.sync(context)).isInstanceOf(SyncResult.Success::class.java)
        val folder = File(context.cacheDir, "smoke-backup").apply { mkdirs() }
        try {
            val backup = DatabaseExporter.exportToDirectory(context, DocumentFile.fromFile(folder), compress = true)
            assertThat(DatabaseImporter.restore(context, Uri.parse(backup.uri.toString()))).isAtLeast(0)
        } finally {
            folder.deleteRecursively()
        }
    }
}
