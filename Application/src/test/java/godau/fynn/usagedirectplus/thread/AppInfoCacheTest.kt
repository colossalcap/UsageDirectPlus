package godau.fynn.usagedirectplus.thread

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.Log
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppInfoCacheTest {

    private val packageManager = mockk<PackageManager>()
    private val context = mockk<Context> {
        every { applicationContext } returns this
        every { packageManager } returns this@AppInfoCacheTest.packageManager
    }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        AppInfoCache.iconMap.clear()
        AppInfoCache.nameMap.clear()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    @Test
    fun `caches icon and converts non-String CharSequence label without ClassCastException`() = runTest {
        val icon = mockk<Drawable>()
        val appInfo = ApplicationInfo()
        val nonStringLabel: CharSequence = StringBuilder("Spannable-like Label")

        every { packageManager.getApplicationIcon("com.visible") } returns icon
        every { packageManager.getApplicationInfo("com.visible", 0) } returns appInfo
        every { packageManager.getApplicationLabel(appInfo) } returns nonStringLabel

        val callbacks = mutableListOf<Pair<Int, String>>()
        AppInfoCache.loadMissing(context, listOf("com.visible")) { idx, pkg ->
            callbacks += idx to pkg
        }

        assertThat(AppInfoCache.iconMap["com.visible"]).isSameInstanceAs(icon)
        assertThat(AppInfoCache.nameMap["com.visible"]).isEqualTo("Spannable-like Label")
        assertThat(callbacks).containsExactly(0 to "com.visible")
    }

    @Test
    fun `NameNotFoundException skips missing package without crashing or invoking callback`() = runTest {
        every { packageManager.getApplicationIcon("com.hidden") } throws
            PackageManager.NameNotFoundException("com.hidden")

        val callbacks = mutableListOf<Pair<Int, String>>()
        AppInfoCache.loadMissing(context, listOf("com.hidden")) { idx, pkg ->
            callbacks += idx to pkg
        }

        assertThat(AppInfoCache.iconMap).doesNotContainKey("com.hidden")
        assertThat(AppInfoCache.nameMap).doesNotContainKey("com.hidden")
        assertThat(callbacks).isEmpty()
    }

    @Test
    fun `mix of visible and invisible packages caches only visible ones`() = runTest {
        val iconA = mockk<Drawable>()
        val appInfoA = ApplicationInfo()
        every { packageManager.getApplicationIcon("com.a") } returns iconA
        every { packageManager.getApplicationInfo("com.a", 0) } returns appInfoA
        every { packageManager.getApplicationLabel(appInfoA) } returns "App A"

        every { packageManager.getApplicationIcon("com.b") } throws
            PackageManager.NameNotFoundException("com.b")

        val iconC = mockk<Drawable>()
        val appInfoC = ApplicationInfo()
        every { packageManager.getApplicationIcon("com.c") } returns iconC
        every { packageManager.getApplicationInfo("com.c", 0) } returns appInfoC
        every { packageManager.getApplicationLabel(appInfoC) } returns "App C"

        val callbacks = mutableListOf<Pair<Int, String>>()
        AppInfoCache.loadMissing(context, listOf("com.a", "com.b", "com.c")) { idx, pkg ->
            callbacks += idx to pkg
        }

        assertThat(AppInfoCache.iconMap.keys).containsExactly("com.a", "com.c")
        assertThat(AppInfoCache.nameMap).containsExactly("com.a", "App A", "com.c", "App C")
        assertThat(callbacks).containsExactly(0 to "com.a", 2 to "com.c").inOrder()
    }
}
