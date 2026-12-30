package com.github.libretube.ui.dialogs

import android.app.Dialog
import android.os.Bundle
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.github.libretube.R
import com.github.libretube.constants.IntentData.appUpdateChangelog
import com.github.libretube.constants.IntentData.appUpdateTag
import com.github.libretube.constants.IntentData.appUpdateURL
import com.github.libretube.util.PrimeUpdater
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * PrimeTube: "new version" dialog with a REAL in-app update flow - pressing
 * download fetches the release APK (with live progress & real cancellation)
 * and hands it to the system installer, which updates the app in place.
 */
class UpdateAvailableDialog : DialogFragment() {

    private var tag: String? = null
    private var changelog: String? = null
    private var apkUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.run {
            tag = getString(appUpdateTag)
            changelog = getString(appUpdateChangelog)
            apkUrl = getString(appUpdateURL)
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.prime_update_available_title) + " · " + tag.orEmpty())
            .setMessage(changelog?.takeIf { it.isNotBlank() } ?: tag.orEmpty())
            .setPositiveButton(R.string.prime_update_download_install) { _, _ ->
                startDownload()
            }
            .setNegativeButton(R.string.tooltip_dismiss, null)
            .create()
    }

    private fun startDownload() {
        val url = apkUrl
        val activity = activity ?: return
        if (url.isNullOrBlank()) {
            Toast.makeText(activity, R.string.prime_update_no_apk, Toast.LENGTH_LONG)
                .show()
            return
        }

        // PrimeTube: indeterminate -> determinate progress dialog owned by the host activity
        val view = activity.layoutInflater.inflate(R.layout.prime_update_progress, null, false)
        val progress = view.findViewById<ProgressBar>(R.id.updateProgress)
        val label = view.findViewById<TextView>(R.id.updateProgressLabel)
        label.setText(R.string.prime_update_checking)

        var downloadJob: Job? = null

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.prime_update)
            .setView(view)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { d, _ ->
                downloadJob?.cancel()
                d.dismiss()
            }
            .create()
        dialog.show()

        downloadJob = activity.lifecycleScope.launch {
            try {
                val file: File = PrimeUpdater.downloadApk(activity, url) { percent ->
                    // PrimeTube: marshal progress updates to UI using activity context
                    // (this DialogFragment is already dismissed once the positive button is tapped)
                    view.post {
                        if (activity.isFinishing || activity.isDestroyed || !dialog.isShowing) {
                            return@post
                        }
                        progress.isIndeterminate = false
                        progress.progress = percent
                        label.text = activity.getString(R.string.prime_update_downloading, percent)
                    }
                }
                if (dialog.isShowing) dialog.dismiss()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, R.string.prime_update_installing, Toast.LENGTH_SHORT)
                        .show()
                    PrimeUpdater.installApk(activity, file)
                }
            } catch (_: CancellationException) {
                if (dialog.isShowing) dialog.dismiss()
            } catch (e: Exception) {
                e.printStackTrace()
                if (dialog.isShowing) dialog.dismiss()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, R.string.prime_update_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
