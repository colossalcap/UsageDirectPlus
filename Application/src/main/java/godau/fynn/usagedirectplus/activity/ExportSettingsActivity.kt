package godau.fynn.usagedirectplus.activity

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityExportSettingsBinding
import godau.fynn.usagedirectplus.persistence.DatabaseExportWorker
import godau.fynn.usagedirectplus.persistence.DatabaseImporter
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.UsageSyncWorker
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class ExportSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityExportSettingsBinding
    private lateinit var prefs: SharedPreferences

    private val pickDirectoryLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val treeUri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
            if (treeUri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                    prefs.edit().putString(DatabaseExportWorker.PREF_EXPORT_URI, treeUri.toString()).apply()
                    updateDirectoryLabel()
                    refreshHealthCard()
                } catch (_: SecurityException) {
                    Toast.makeText(this, R.string.export_permission_error, Toast.LENGTH_LONG).show()
                }
            }
        }

    private val pickBackupLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) restore(uri) }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshHealthCard() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityExportSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = getSharedPreferences(HistoryDatabase.DATABASE_NAME, MODE_PRIVATE)
        setupHealthCardActions()
        setupExportControls()
        binding.restoreButton.setOnClickListener { pickBackupLauncher.launch(arrayOf("*/*")) }
        if (savedInstanceState == null && binding.exportToggle.isChecked) requestNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        updateDirectoryLabel()
        refreshHealthCard()
    }

    @SuppressLint("BatteryLife")
    private fun setupHealthCardActions() {
        binding.healthBatteryButton.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        binding.healthAppInfoButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        binding.syncNowButton.setOnClickListener {
            binding.syncNowButton.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                UsageSyncWorker.sync(this@ExportSettingsActivity)
                withContext(Dispatchers.Main) {
                    binding.syncNowButton.isEnabled = true
                    Toast.makeText(this@ExportSettingsActivity, R.string.export_settings_sync_done, Toast.LENGTH_SHORT).show()
                    refreshHealthCard()
                }
            }
        }
    }

    private fun setupExportControls() {
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, INTERVAL_LABELS).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.exportIntervalSpinner.adapter = adapter
        INTERVAL_VALUES.indexOf(prefs.getLong(DatabaseExportWorker.PREF_EXPORT_INTERVAL_HOURS, 24L))
            .takeIf { it >= 0 }?.let(binding.exportIntervalSpinner::setSelection)

        val fixed = prefs.getBoolean(DatabaseExportWorker.PREF_EXPORT_FIXED_FILENAME, false)
        binding.exportFixedFilenameSwitch.isChecked = fixed
        binding.exportRemoveOldSwitch.visibility = if (fixed) View.GONE else View.VISIBLE
        binding.exportFixedFilenameSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(DatabaseExportWorker.PREF_EXPORT_FIXED_FILENAME, checked).apply()
            binding.exportRemoveOldSwitch.visibility = if (checked) View.GONE else View.VISIBLE
        }
        binding.exportRemoveOldSwitch.isChecked = prefs.getBoolean(DatabaseExportWorker.PREF_EXPORT_REMOVE_OLD, false)
        binding.exportRemoveOldSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(DatabaseExportWorker.PREF_EXPORT_REMOVE_OLD, checked).apply()
        }
        binding.exportCompressSwitch.isChecked = prefs.getBoolean(DatabaseExportWorker.PREF_EXPORT_COMPRESS, false)
        binding.exportCompressSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(DatabaseExportWorker.PREF_EXPORT_COMPRESS, checked).apply()
        }

        // Directory picker is ALWAYS enabled (fixes Catch-22 deadlock on fresh installs)
        binding.exportDirectoryButton.isEnabled = true
        binding.exportDirectoryButton.setOnClickListener {
            pickDirectoryLauncher.launch(
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            )
        }

        val enabled = prefs.getBoolean(DatabaseExportWorker.PREF_EXPORT_ENABLED, false)
        binding.exportToggle.isChecked = enabled
        setScheduleControlsEnabled(enabled)
        binding.exportToggle.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (prefs.getString(DatabaseExportWorker.PREF_EXPORT_URI, null).isNullOrBlank()) {
                    Toast.makeText(this, R.string.export_settings_pick_directory_first, Toast.LENGTH_SHORT).show()
                    binding.exportToggle.isChecked = false
                    return@setOnCheckedChangeListener
                }
                prefs.edit().putBoolean(DatabaseExportWorker.PREF_EXPORT_ENABLED, true).apply()
                setScheduleControlsEnabled(true)
                requestNotificationPermission()
                DatabaseExportWorker.schedule(this, INTERVAL_VALUES[binding.exportIntervalSpinner.selectedItemPosition])
            } else {
                prefs.edit().putBoolean(DatabaseExportWorker.PREF_EXPORT_ENABLED, false).apply()
                setScheduleControlsEnabled(false)
                DatabaseExportWorker.cancel(this)
            }
        }

        binding.exportIntervalSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val interval = INTERVAL_VALUES[position]
                prefs.edit().putLong(DatabaseExportWorker.PREF_EXPORT_INTERVAL_HOURS, interval).apply()
                if (binding.exportToggle.isChecked) DatabaseExportWorker.schedule(this@ExportSettingsActivity, interval)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.exportNowButton.isEnabled = true
        binding.exportNowButton.setOnClickListener {
            if (prefs.getString(DatabaseExportWorker.PREF_EXPORT_URI, null).isNullOrBlank()) {
                Toast.makeText(this, R.string.export_settings_pick_directory_first, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            WorkManager.getInstance(this).enqueue(OneTimeWorkRequestBuilder<DatabaseExportWorker>().build())
            Toast.makeText(this, R.string.export_settings_export_queued, Toast.LENGTH_SHORT).show()
        }
    }

    /** Without this permission, Android 13 and later silently drop the alerts about failed backups. */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun restore(uri: Uri) {
        binding.restoreButton.isEnabled = false
        lifecycleScope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    val days = DatabaseImporter.restore(applicationContext, uri)
                    resources.getQuantityString(R.plurals.restore_done, days, days)
                } catch (e: IOException) {
                    getString(R.string.restore_failed, e.message)
                }
            }
            binding.restoreButton.isEnabled = true
            Toast.makeText(this@ExportSettingsActivity, message, Toast.LENGTH_LONG).show()
            refreshHealthCard()
        }
    }

    private fun setScheduleControlsEnabled(enabled: Boolean) {
        binding.exportIntervalSpinner.isEnabled = enabled
        binding.exportFixedFilenameSwitch.isEnabled = enabled
        binding.exportRemoveOldSwitch.isEnabled = enabled
        binding.exportCompressSwitch.isEnabled = enabled
    }

    private fun updateDirectoryLabel() {
        val uriString = prefs.getString(DatabaseExportWorker.PREF_EXPORT_URI, null)
        if (uriString.isNullOrBlank()) {
            binding.exportDirectoryLabel.setText(R.string.export_settings_no_directory)
            return
        }
        val uri = Uri.parse(uriString)
        val dir = try { DocumentFile.fromTreeUri(this, uri) } catch (_: SecurityException) { null }
        binding.exportDirectoryLabel.text = dir?.name ?: uri.lastPathSegment
    }

    private fun refreshHealthCard() {
        val ignoringBattery = (getSystemService(POWER_SERVICE) as? PowerManager)?.isIgnoringBatteryOptimizations(packageName) == true
        val hasUsageAccess = UsageStatsManagerWrapper.isPermissionGranted(this)
        val hasNotifications = NotificationManagerCompat.from(this).areNotificationsEnabled()

        lifecycleScope.launch(Dispatchers.IO) {
            val db = HistoryDatabase.get(this@ExportSettingsActivity)
            val days = db.getUsageStatsDao().getDaysStoredAmount()
            val hours = db.getUsageStatsDao().getTotalTimeUsed() / 3_600_000L
            val intervals = db.getUsageIntervalDao().getCount()
            val screenEvs = db.getScreenEventDao().getCount()
            val syncTime = prefs.getLong(UsageSyncWorker.PREF_LAST_SYNC_TIME, 0L)
            val syncStatus = prefs.getString(UsageSyncWorker.PREF_LAST_SYNC_STATUS, "Never") ?: "Never"
            val expTime = prefs.getLong(DatabaseExportWorker.PREF_LAST_EXPORT_TIME, 0L)
            val expStatus = prefs.getString(DatabaseExportWorker.PREF_LAST_EXPORT_STATUS, "Never") ?: "Never"
            val expBytes = prefs.getLong(DatabaseExportWorker.PREF_LAST_EXPORT_BYTES, 0L)
            val sizeStr = if (expBytes > 0L) " • ${expBytes / 1024L} KB" else ""

            val summary = buildString {
                appendLine("Usage Access: ${if (hasUsageAccess) "Granted" else "MISSING (re-grant!)"}")
                appendLine("Battery Optimization: ${if (ignoringBattery) "Unrestricted (OK)" else "Restricted (tap below for ColorOS)"}")
                appendLine("Failure Alerts: ${if (hasNotifications) "On" else "Off (notifications are blocked)"}")
                appendLine("Stored History: $days days • ${hours}h • $intervals sessions • $screenEvs screen events")
                appendLine("Last Sync: ${formatTime(syncTime)} ($syncStatus)")
                append("Last Export: ${formatTime(expTime)} ($expStatus$sizeStr)")
            }
            withContext(Dispatchers.Main) {
                binding.healthStatusText.text = summary
                binding.healthBatteryButton.isEnabled = !ignoringBattery
            }
        }
    }

    private fun formatTime(epochMs: Long): String =
        if (epochMs <= 0L) "Never"
        else DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    companion object {
        private val INTERVAL_VALUES = longArrayOf(6, 12, 24, 48, 168)
        private val INTERVAL_LABELS = arrayOf("6 hours", "12 hours", "24 hours", "48 hours", "7 days")
    }
}
