package godau.fynn.usagedirectplus.activity

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.ContextMenu
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.BuildConfig
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityAppUsageStatisticsBinding
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.UsageSyncWorker
import godau.fynn.usagedirectplus.view.adapter.UsagePagerAdapter
import godau.fynn.usagedirectplus.view.dialog.ExportDialog
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SourceAppUsageStatisticsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAppUsageStatisticsBinding
    private lateinit var pagerAdapter: UsagePagerAdapter
    private var lastContextMenuTag: Any? = null
    private var currentExportDialog: ExportDialog? = null

    private val grantPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { recreate() }

    private val colorActivityLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == Activity.RESULT_OK) reload() }

    val exportDirectoryPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                    currentExportDialog?.onDirectorySelected(uri)
                } catch (_: SecurityException) {
                    Toast.makeText(this, R.string.export_permission_error, Toast.LENGTH_LONG).show()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppUsageStatisticsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.elevation?.let { binding.viewpagertab.elevation = it }
        pagerAdapter = UsagePagerAdapter(this)

        if (!UsageStatsManagerWrapper.isPermissionGranted(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.explanation_access_appusage_title)
                .setMessage(R.string.explanation_access_appusage_message)
                .setPositiveButton(R.string.go) { _, _ -> grantPermissionLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                .setNegativeButton(R.string.leave_app) { _, _ -> finish() }
                .setCancelable(false)
                .show()
            return
        }

        UsageSyncWorker.schedule(this)
        binding.progress.visibility = View.VISIBLE

        lifecycleScope.launch(Dispatchers.IO) {
            UsageSyncWorker.sync(this@SourceAppUsageStatisticsActivity)
            pagerAdapter.loadFromDatabase()
            withContext(Dispatchers.Main) {
                binding.viewpager.adapter = pagerAdapter
                binding.viewpager.offscreenPageLimit = 3
                if (pagerAdapter.count > 0) binding.viewpager.currentItem = pagerAdapter.count - 1
                binding.viewpagertab.setViewPager(binding.viewpager)
                binding.progress.visibility = View.GONE
                invalidateOptionsMenu()
            }
            while (isActive) {
                delay(RELOAD_INTERVAL_MS)
                withContext(Dispatchers.Main) { reload() }
            }
        }
    }

    private fun reload() {
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            UsageSyncWorker.sync(this@SourceAppUsageStatisticsActivity)
            pagerAdapter.loadFromDatabase()
            withContext(Dispatchers.Main) {
                pagerAdapter.notifyDataSetChanged()
                if (pagerAdapter.count > 0 && binding.viewpager.currentItem >= pagerAdapter.count) {
                    binding.viewpager.currentItem = pagerAdapter.count - 1
                }
                binding.viewpagertab.setViewPager(binding.viewpager)
                binding.progress.visibility = View.GONE
                invalidateOptionsMenu()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu, menu)
        lifecycleScope.launch(Dispatchers.IO) {
            val hasHidden = HistoryDatabase.get(this@SourceAppUsageStatisticsActivity).getUsageStatsDao().getHiddenAmount() > 0
            withContext(Dispatchers.Main) { menu.findItem(R.id.menu_restore_hidden)?.isVisible = hasHidden }
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_charts -> startActivity(Intent(this, ChartsActivity::class.java))
            R.id.menu_color -> colorActivityLauncher.launch(Intent(this, ColorActivity::class.java))
            R.id.menu_reload -> reload()
            R.id.menu_export_settings -> startActivity(Intent(this, ExportSettingsActivity::class.java))
            R.id.menu_export_database -> ExportDialog(this, exportDirectoryPickerLauncher).also { currentExportDialog = it }.show()
            R.id.menu_restore_hidden -> showRestoreHiddenDialog()
            R.id.menu_about -> MaterialAlertDialogBuilder(this)
                .setTitle(R.string.app_name)
                .setMessage(getString(R.string.about_message, BuildConfig.VERSION_NAME))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showRestoreHiddenDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val dao = HistoryDatabase.get(this@SourceAppUsageStatisticsActivity).getUsageStatsDao()
            val count = dao.getHiddenAmount()
            withContext(Dispatchers.Main) {
                MaterialAlertDialogBuilder(this@SourceAppUsageStatisticsActivity)
                    .setTitle(R.string.menu_restore_hidden)
                    .setMessage(resources.getQuantityString(R.plurals.menu_restore_hidden_details, count, count))
                    .setPositiveButton(R.string.menu_restore_hidden_positive) { _, _ ->
                        lifecycleScope.launch(Dispatchers.IO) { dao.markUnhiddenAll(); withContext(Dispatchers.Main) { reload() } }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    override fun onCreateContextMenu(menu: ContextMenu, v: View, menuInfo: ContextMenu.ContextMenuInfo?) {
        menuInflater.inflate(R.menu.usagestat_context_menu, menu)
        lastContextMenuTag = v.tag
    }

    override fun onContextItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.menu_context_hide) {
            val stat = lastContextMenuTag as? SimpleUsageStat ?: return false
            lifecycleScope.launch(Dispatchers.IO) {
                HistoryDatabase.get(this@SourceAppUsageStatisticsActivity).getUsageStatsDao().markHidden(stat)
                withContext(Dispatchers.Main) { reload() }
            }
            return true
        }
        return super.onContextItemSelected(item)
    }

    override fun onDestroy() {
        if (::pagerAdapter.isInitialized) pagerAdapter.clearPool()
        super.onDestroy()
    }

    companion object {
        private const val RELOAD_INTERVAL_MS = 5L * 60 * 1000
    }
}
