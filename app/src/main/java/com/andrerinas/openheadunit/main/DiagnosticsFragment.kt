package com.andrerinas.openheadunit.main

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.CompoundButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.DiagnosticExportStore
import com.andrerinas.openheadunit.utils.DiagnosticReport
import com.andrerinas.openheadunit.utils.report.AutoReportPrefs
import com.andrerinas.openheadunit.utils.report.GitHubReportAuthStore
import com.andrerinas.openheadunit.utils.report.ReportQrDialog
import com.andrerinas.openheadunit.utils.report.ReportUploadDialog
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiagnosticsFragment : Fragment(R.layout.fragment_diagnostics) {
    private var exporting = false
    private val destination = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) export(uri)
    }
    private val autoReportChanged = CompoundButton.OnCheckedChangeListener { button, checked ->
        AutoReportPrefs(button.context).enabled = checked
        AppLog.i("AutoReport: automatic reports turned %s", if (checked) "on" else "off")
    }
    override fun onViewCreated(view: View, state: Bundle?) {
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { findNavController().popBackStack() }
        view.findViewById<View>(R.id.save_diagnostic_report).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 29) export() else chooseLocation()
        }
        view.findViewById<View>(R.id.choose_diagnostic_location).setOnClickListener { chooseLocation() }
        view.findViewById<View>(R.id.send_report_github).setOnClickListener {
            ReportUploadDialog.show(this) { refreshGitHubSignIn() }
        }
        view.findViewById<View>(R.id.show_report_qr).setOnClickListener { ReportQrDialog.show(this) }
        view.findViewById<View>(R.id.forget_github_sign_in).setOnClickListener { confirmForgetGitHubSignIn() }
        val autoReport = view.findViewById<MaterialSwitch>(R.id.auto_report_switch)
        autoReport.setOnCheckedChangeListener(autoReportChanged)
        // The whole row is the touch target, as a switch alone is small to hit in a moving car.
        view.findViewById<View>(R.id.auto_report_row).setOnClickListener { if (autoReport.isEnabled) autoReport.toggle() }
    }

    override fun onResume() {
        super.onResume()
        refreshGitHubSignIn()
    }

    /** The "Forget GitHub sign-in" button is there only while a sign-in is stored. */
    private fun refreshGitHubSignIn() {
        // Also called when a dialog closes, which can come after this screen is gone.
        val context = context ?: return
        val signedIn = GitHubReportAuthStore(context).isSignedIn
        view?.findViewById<View>(R.id.forget_github_sign_in)?.visibility = if (signedIn) View.VISIBLE else View.GONE
        refreshAutoReport(signedIn)
    }

    /**
     * Automatic reports use the stored sign-in and never sign in themselves, so the switch works
     * only while one is stored. Without one it shows off; the saved choice is kept for later.
     */
    private fun refreshAutoReport(signedIn: Boolean) {
        val root = view ?: return
        val toggle = root.findViewById<MaterialSwitch>(R.id.auto_report_switch) ?: return
        toggle.setOnCheckedChangeListener(null)
        toggle.isChecked = signedIn && AutoReportPrefs(root.context).enabled
        toggle.isEnabled = signedIn
        toggle.setOnCheckedChangeListener(autoReportChanged)
        root.findViewById<View>(R.id.auto_report_row)?.isEnabled = signedIn
        root.findViewById<View>(R.id.auto_report_label)?.alpha = if (signedIn) 1f else 0.5f
        root.findViewById<TextView>(R.id.auto_report_hint)
            ?.setText(if (signedIn) R.string.auto_report_hint else R.string.auto_report_needs_sign_in)
    }

    private fun confirmForgetGitHubSignIn() {
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.forget_github_sign_in_title)
            .setMessage(R.string.forget_github_sign_in_message)
            .setPositiveButton(R.string.forget_github_sign_in_confirm) { _, _ ->
                GitHubReportAuthStore(requireContext()).forget()
                AppLog.i("GitHubReport: GitHub sign-in forgotten on this unit")
                refreshGitHubSignIn()
                Toast.makeText(requireContext(), getString(R.string.github_sign_in_forgotten), Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
    private fun fileName() = "BLYD-report-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
    private fun chooseLocation() {
        runCatching { destination.launch(fileName()) }.onFailure {
            Toast.makeText(requireContext(), getString(R.string.diagnostic_file_picker_unavailable), Toast.LENGTH_LONG).show()
        }
    }
    private fun export(destination: Uri? = null) {
        if (exporting) return
        exporting = true
        val context = requireContext().applicationContext
        val fileName = fileName()
        val button = view?.findViewById<MaterialButton>(R.id.save_diagnostic_report)
        button?.apply { isEnabled = false; text = getString(R.string.diagnostic_saving_report) }
        view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = false
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val report = DiagnosticReport.build(context)
                    if (destination != null) {
                        DiagnosticExportStore.write(context.contentResolver, destination, report)
                        destination
                    } else {
                        check(Build.VERSION.SDK_INT >= 29)
                        DiagnosticExportStore.saveToDownloads(context.contentResolver, fileName, report)
                    }
                }
            }
            exporting = false
            if (!isAdded || view == null) return@launch
            button?.apply { isEnabled = true; text = getString(R.string.save_diagnostic_report) }
            view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = true
            result.onSuccess { uri ->
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(getString(R.string.diagnostic_report_saved))
                    .setMessage(if (destination == null) "Downloads/BLYD/$fileName" else getString(R.string.diagnostic_saved_to_your_selected_location))
                    .setPositiveButton(R.string.share) { _, _ ->
                        runCatching {
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                clipData = android.content.ClipData.newRawUri("Diagnostic report", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, getString(R.string.diagnostic_share_diagnostic_report)))
                        }.onFailure { Toast.makeText(requireContext(), getString(R.string.diagnostic_share_manually), Toast.LENGTH_LONG).show() }
                    }.setNegativeButton(getString(R.string.diagnostic_done), null).show()
            }.onFailure {
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(getString(R.string.diagnostic_could_not_save_the_report))
                    .setMessage(getString(R.string.diagnostic_save_failure_hint))
                    .setPositiveButton(getString(R.string.diagnostic_choose_location)) { _, _ -> chooseLocation() }
                    .setNegativeButton(R.string.close, null).show()
            }
        }
    }
}
