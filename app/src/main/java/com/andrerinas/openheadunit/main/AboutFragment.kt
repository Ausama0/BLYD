package com.andrerinas.openheadunit.main

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Html
import android.text.Spanned
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.update.UpdateChecker
import com.andrerinas.openheadunit.utils.update.UpdateState
import com.andrerinas.openheadunit.utils.update.UpdateText
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.util.Calendar

class AboutFragment : Fragment() {

    private var updateStatus: TextView? = null
    private var updateProgress: ProgressBar? = null
    private var updateButton: MaterialButton? = null
    private var updateDialog: AlertDialog? = null
    /** The driver tapped "Check for updates": a release found by that check opens a dialog. */
    private var answerCheckWithDialog = false
    /** Android's "Install unknown apps" screen was opened; this step continues on return. */
    private var afterPermission: UpdateChecker.Action? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_about, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val toolbar = view.findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener {
            findNavController().popBackStack()
        }

        val copyrightText = view.findViewById<TextView>(R.id.copyright_text)
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        copyrightText.text = getString(R.string.copyright, currentYear)

        val contentText = view.findViewById<TextView>(R.id.about_content_text)
        
        val sb = StringBuilder()
        sb.append("<b>Special thanks to Mike Reidis for the original idea and android auto protocol and code.</b><br/>")
        sb.append("<a href=\"https://github.com/mikereidis/headunit\">https://github.com/mikereidis/headunit</a><br/><br/>")
        sb.append("<h3>BLYD ${com.andrerinas.openheadunit.BuildConfig.VERSION_NAME}</h3>")
        sb.append("<a href=\"https://github.com/Ausama0/BLYD\">BLYD source and releases</a><br/>")
        sb.append("Based on <a href=\"https://github.com/shihabal3amri/DiAuto\">DiAuto</a> and <a href=\"https://github.com/andreknieriem/open-headunit\">Open Headunit</a> (AGPL-3.0)<br/>")
        sb.append("An independent Android Auto receiver for BYD DiLink. Based on ")
        sb.append("<a href=\"https://github.com/andreknieriem/open-headunit\">Open Headunit</a>. ")
        sb.append("Thanks to its authors and contributors. Not affiliated with Google or BYD.<br/><br/>")

        sb.append(parseMarkdownToHtml(readAsset("CHANGELOG.md")))
        sb.append("<br/><br/>")

        sb.append("<h3>LICENSE</h3>")
        // License is plain text, preserve newlines
        val license = readAsset("LICENSE").replace("\n", "<br/>")
        sb.append(license)

        contentText.text = fromHtml(sb.toString())
        contentText.movementMethod = android.text.method.LinkMovementMethod.getInstance() // Make links clickable

        if (savedInstanceState != null) {
            answerCheckWithDialog = savedInstanceState.getBoolean(STATE_ANSWER_WITH_DIALOG, false)
            val pending = savedInstanceState.getString(STATE_AFTER_PERMISSION)
            afterPermission = UpdateChecker.Action.values().firstOrNull { it.name == pending }
        }
        bindUpdates(view)
    }

    override fun onResume() {
        super.onResume()
        val step = afterPermission ?: return
        afterPermission = null
        val ctx = context ?: return
        if (UpdateChecker.needsInstallPermission(ctx)) {
            Toast.makeText(ctx, R.string.update_permission_still_missing, Toast.LENGTH_LONG).show()
            return
        }
        if (UpdateChecker.action() == step) continueUpdate(step)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ANSWER_WITH_DIALOG, answerCheckWithDialog)
        afterPermission?.let { outState.putString(STATE_AFTER_PERMISSION, it.name) }
    }

    override fun onDestroyView() {
        updateDialog?.dismiss()
        updateDialog = null
        updateStatus = null
        updateProgress = null
        updateButton = null
        super.onDestroyView()
    }

    // --- Updates: Check -> "BLYD x is available" -> Download and install -> Android's prompt ---

    private fun bindUpdates(view: View) {
        updateStatus = view.findViewById(R.id.update_status)
        updateProgress = view.findViewById(R.id.update_progress)
        updateButton = view.findViewById<MaterialButton>(R.id.update_button).also { button ->
            button.setOnClickListener { onUpdateButton() }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                UpdateChecker.state.collect { renderUpdate(it) }
            }
        }
    }

    private fun renderUpdate(state: UpdateState) {
        val ctx = context ?: return
        val status = updateStatus ?: return
        val progress = updateProgress ?: return
        val button = updateButton ?: return

        status.text = UpdateText.status(ctx, state)
        val color = when (state) {
            is UpdateState.Available, is UpdateState.ReadyToInstall -> R.color.da_accent
            is UpdateState.Failed -> R.color.da_text
            else -> R.color.da_muted
        }
        status.setTextColor(ContextCompat.getColor(ctx, color))

        when (state) {
            is UpdateState.Downloading -> {
                progress.visibility = View.VISIBLE
                progress.isIndeterminate = state.progress < 0
                if (state.progress >= 0) progress.progress = state.progress
            }
            is UpdateState.Checking, is UpdateState.Installing -> {
                progress.visibility = View.VISIBLE
                progress.isIndeterminate = true
            }
            else -> progress.visibility = View.GONE
        }

        val action = UpdateChecker.action()
        val failed = state is UpdateState.Failed
        button.isEnabled = action != UpdateChecker.Action.NONE
        button.setText(
            when (action) {
                UpdateChecker.Action.CHECK -> if (failed) R.string.update_try_again else R.string.update_check
                UpdateChecker.Action.DOWNLOAD -> if (failed) R.string.update_try_again else R.string.update_download_and_install
                UpdateChecker.Action.INSTALL -> if (failed) R.string.update_try_again else R.string.update_install
                UpdateChecker.Action.OPEN_DOWNLOAD_PAGE -> R.string.update_open_download_page
                UpdateChecker.Action.CANCEL -> R.string.update_cancel_download
                UpdateChecker.Action.NONE -> R.string.update_check
            }
        )

        when (state) {
            is UpdateState.Checking -> Unit
            is UpdateState.Available -> if (answerCheckWithDialog) {
                answerCheckWithDialog = false
                showAvailable(state)
            }
            else -> answerCheckWithDialog = false
        }
    }

    private fun onUpdateButton() {
        val ctx = context ?: return
        when (UpdateChecker.action()) {
            UpdateChecker.Action.CHECK -> {
                answerCheckWithDialog = true
                UpdateChecker.check(ctx)
            }
            UpdateChecker.Action.DOWNLOAD -> withInstallPermission(UpdateChecker.Action.DOWNLOAD)
            UpdateChecker.Action.INSTALL -> withInstallPermission(UpdateChecker.Action.INSTALL)
            UpdateChecker.Action.OPEN_DOWNLOAD_PAGE -> {
                val available = UpdateChecker.state.value as? UpdateState.Available
                if (available != null) showDownloadPage(available.version) else openDownloadPage()
            }
            UpdateChecker.Action.CANCEL -> UpdateChecker.cancel()
            UpdateChecker.Action.NONE -> Unit
        }
    }

    private fun showAvailable(state: UpdateState.Available) {
        if (!state.canInstall) {
            showDownloadPage(state.version)
            return
        }
        val ctx = context ?: return
        showDialog(
            MaterialAlertDialogBuilder(ctx, R.style.DarkAlertDialog)
                .setTitle(getString(R.string.update_available_title, state.version))
                .setMessage(state.notes.ifEmpty { getString(R.string.update_available_no_notes) })
                .setPositiveButton(R.string.update_download_and_install) { _, _ ->
                    withInstallPermission(UpdateChecker.Action.DOWNLOAD)
                }
                .setNegativeButton(R.string.update_later, null)
        )
    }

    /** A test build (or Android before 5.0) cannot install the release: point to the download page. */
    private fun showDownloadPage(version: String) {
        val ctx = context ?: return
        val url = UpdateChecker.DOWNLOAD_PAGE_URL
        val message = if (UpdateChecker.isTestBuild(ctx)) {
            getString(R.string.update_test_build_message, version, url)
        } else {
            getString(R.string.update_old_android_message, version, url)
        }
        showDialog(
            MaterialAlertDialogBuilder(ctx, R.style.DarkAlertDialog)
                .setTitle(getString(R.string.update_available_title, version))
                .setMessage(message)
                .setPositiveButton(R.string.update_open_download_page) { _, _ -> openDownloadPage() }
                .setNegativeButton(R.string.close, null)
        )
    }

    /** From Android 8.0, BLYD must be allowed to install apps: explain, then open that setting. */
    private fun withInstallPermission(step: UpdateChecker.Action) {
        val ctx = context ?: return
        if (!UpdateChecker.needsInstallPermission(ctx)) {
            continueUpdate(step)
            return
        }
        showDialog(
            MaterialAlertDialogBuilder(ctx, R.style.DarkAlertDialog)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_message)
                .setPositiveButton(R.string.update_open_settings) { _, _ -> openInstallSettings(step) }
                // Some head units never keep this setting; Android's installer then asks itself.
                .setNeutralButton(R.string.update_try_anyway) { _, _ -> continueUpdate(step) }
                .setNegativeButton(R.string.cancel, null)
        )
    }

    private fun openInstallSettings(step: UpdateChecker.Action) {
        val ctx = context ?: return
        val intent = UpdateChecker.installPermissionIntent(ctx)
        if (intent == null) {
            continueUpdate(step)
            return
        }
        try {
            startActivity(intent)
            afterPermission = step
        } catch (e: RuntimeException) {
            // Stripped-down car settings may not have this screen.
            Toast.makeText(ctx, R.string.update_settings_missing, Toast.LENGTH_LONG).show()
            continueUpdate(step)
        }
    }

    private fun continueUpdate(step: UpdateChecker.Action) {
        val ctx = context ?: return
        when (step) {
            UpdateChecker.Action.DOWNLOAD -> UpdateChecker.downloadAndInstall(ctx)
            UpdateChecker.Action.INSTALL -> UpdateChecker.install(ctx)
            else -> Unit
        }
    }

    private fun openDownloadPage() {
        val ctx = context ?: return
        val url = UpdateChecker.DOWNLOAD_PAGE_URL
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: RuntimeException) {
            Toast.makeText(ctx, getString(R.string.update_browser_missing, url), Toast.LENGTH_LONG).show()
        }
    }

    private fun showDialog(builder: MaterialAlertDialogBuilder) {
        updateDialog?.dismiss()
        updateDialog = builder.show()
    }

    private fun readAsset(fileName: String): String {
        return try {
            requireContext().assets.open(fileName).bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            "Error loading $fileName"
        }
    }

    private fun parseMarkdownToHtml(markdown: String): String {
        var html = markdown
        // Headers
        html = html.replace(Regex("### (.*)"), "<h4>$1</h4>")
        html = html.replace(Regex("## (.*)"), "<h3>$1</h3>")
        html = html.replace(Regex("# (.*)"), "<h2>$1</h2>")
        
        // Bold
        html = html.replace(Regex("\\*\\*(.*?)\\*\\*"), "<b>$1</b>")
        
        // Lists
        html = html.replace(Regex("\n- (.*)"), "<br/>&#8226; $1")
        
        // Newlines (Markdown preserves single newlines as space, but we want break for readability in log?)
        // Actually, let's just replace double newlines with paragraph, and single with br?
        // Simple approach: Replace \n with <br/> but be careful not to break tags.
        // For list items we already handled the newline prefix.
        
        // Let's replace remaining newlines that are not part of tags
        // This is tricky with regex. 
        // Better: replace all \n with <br/> at the end?
        // The list replacement consumed the \n before the dash.
        
        return html
    }

    private fun fromHtml(html: String): Spanned {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
        } else {
            @Suppress("DEPRECATION")
            Html.fromHtml(html)
        }
    }

    private companion object {
        const val STATE_ANSWER_WITH_DIALOG = "update_answer_with_dialog"
        const val STATE_AFTER_PERMISSION = "update_after_permission"
    }
}
