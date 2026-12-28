package godau.fynn.usagedirectplus.view.dialog

import android.content.ActivityNotFoundException
import android.net.Uri
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.activity.SourceAppUsageStatisticsActivity
import godau.fynn.usagedirectplus.databinding.DialogExportBinding
import godau.fynn.usagedirectplus.persistence.DatabaseExporter
import godau.fynn.usagedirectplus.persistence.ExportDirectoryMemory
import godau.fynn.usagedirectplus.persistence.ExportResult
import godau.fynn.usagedirectplus.persistence.ShareExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class ExportDialog(
    private val activity: SourceAppUsageStatisticsActivity,
    private val directoryPickerLauncher: ActivityResultLauncher<Uri?>
) : MaterialAlertDialogBuilder(activity) {

    private val binding = DialogExportBinding.inflate(LayoutInflater.from(context))
    private val directoryMemory = ExportDirectoryMemory.of(activity)
    private var selectedDirectoryUri: Uri? = null

    init {
        setTitle(R.string.export_title)
        setView(binding.root)
        directoryMemory.recall()?.let { uri ->
            val dir = safeTree(uri)
            if (dir != null && dir.exists() && dir.canWrite()) showSelectedDirectory(uri, dir)
            else directoryMemory.forget()
        }
        binding.exportDirectoryButton.setOnClickListener { directoryPickerLauncher.launch(selectedDirectoryUri) }
        setPositiveButton(R.string.go, null)
        setNegativeButton(R.string.cancel, null)
    }

    override fun show(): AlertDialog {
        val dialog = super.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val uri = selectedDirectoryUri
            if (uri == null) {
                Toast.makeText(activity, R.string.export_settings_pick_directory_first, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val dir = safeTree(uri)
            if (dir == null || !dir.exists() || !dir.canWrite()) {
                Toast.makeText(activity, R.string.export_io_error, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val compress = binding.exportCompressSwitch.isChecked
            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val result = DatabaseExporter.exportToDirectory(activity, dir, compress)
                    withContext(Dispatchers.Main) { dialog.dismiss(); showShareDialog(result) }
                } catch (_: IOException) {
                    withContext(Dispatchers.Main) { Toast.makeText(activity, R.string.export_io_error, Toast.LENGTH_SHORT).show() }
                }
            }
        }
        return dialog
    }

    private fun showShareDialog(result: ExportResult) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.export_okay)
            .setMessage(activity.getString(R.string.export_share_message, result.filename))
            .setPositiveButton(R.string.export_share) { _, _ ->
                try {
                    activity.startActivity(ShareExport.buildChooser(activity, result.uri, result.filename))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(activity, R.string.export_share_no_app, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.export_share_done, null)
            .show()
    }

    fun onDirectorySelected(uri: Uri) {
        directoryMemory.remember(uri)
        showSelectedDirectory(uri, safeTree(uri))
    }

    private fun safeTree(uri: Uri): DocumentFile? =
        try { DocumentFile.fromTreeUri(activity, uri) } catch (_: SecurityException) { null }

    private fun showSelectedDirectory(uri: Uri, directory: DocumentFile?) {
        selectedDirectoryUri = uri
        binding.exportDirectoryLabel.text = directory?.name ?: uri.lastPathSegment
    }
}
