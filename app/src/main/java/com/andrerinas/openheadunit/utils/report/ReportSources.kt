package com.andrerinas.openheadunit.utils.report

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.DiagnosticReport
import com.andrerinas.openheadunit.utils.WirelessStatus
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** The Android side of report sending: the report itself, this unit's details, and QR pictures. */
internal object ReportSources {
    fun userAgent() = "BLYD/${BuildConfig.VERSION_NAME}"

    /** The redacted diagnostic report, or null when this unit could not produce one. Off the main thread. */
    fun buildReport(context: Context): String? = try {
        DiagnosticReport.build(context)
    } catch (e: Exception) {
        AppLog.e("GitHubReport: could not build the diagnostic report", e)
        null
    }

    /** Call after [buildReport], which refreshes the wireless checklist the summary reads. */
    fun summary(report: String, gistUrl: String?): IssueLinkBuilder.Summary {
        val checklist = WirelessStatus.state.value
        return IssueLinkBuilder.Summary(
            appVersion = BuildConfig.VERSION_NAME,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            display = Build.DISPLAY.orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdk = Build.VERSION.SDK_INT,
            steps = WirelessStatus.Step.values().map { step ->
                step.name.lowercase() to (checklist.steps[step]?.name?.lowercase() ?: "unknown")
            },
            problems = checklist.problems.map { it.name.lowercase() },
            keyLines = IssueLinkBuilder.keyLines(report),
            gistUrl = gistUrl,
        )
    }

    fun issueLink(context: Context, report: String, gistUrl: String?): String =
        IssueLinkBuilder.build(context.getString(R.string.github_issues_url), summary(report, gistUrl))

    /**
     * A QR code [size] pixels square. The dialogs draw it on a white frame, which is the quiet zone,
     * so the code keeps a one-module margin and gets bigger modules: the issue link fills a dense
     * code that a phone has to read off a car screen.
     */
    fun qr(content: String, size: Int): Bitmap? = try {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) pixels[row + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
        }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    } catch (e: Exception) {
        AppLog.e("GitHubReport: could not draw a QR code (%d characters)", content.length)
        null
    }

    /** Dismisses [dialog] with the screen that showed it, and runs [onDismiss] however it closes. */
    fun bind(owner: LifecycleOwner, dialog: Dialog, onDismiss: () -> Unit) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) dialog.dismiss()
        }
        owner.lifecycle.addObserver(observer)
        dialog.setOnDismissListener {
            owner.lifecycle.removeObserver(observer)
            onDismiss()
        }
    }
}
