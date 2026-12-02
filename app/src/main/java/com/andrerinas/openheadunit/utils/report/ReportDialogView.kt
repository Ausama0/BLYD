package com.andrerinas.openheadunit.utils.report

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.MarginLayoutParamsCompat
import com.andrerinas.openheadunit.R

/**
 * The body of the report dialogs: a QR code beside (or, on a tall screen, above) a message, an
 * optional big code, a hint and a spinner. Built in code so the dialogs need no layout files.
 */
internal class ReportDialogView(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private val wide = context.resources.displayMetrics.let { it.widthPixels > it.heightPixels }

    private val qrFrame = FrameLayout(context).apply {
        setBackgroundColor(Color.WHITE)
        val pad = dp(10)
        setPadding(pad, pad, pad, pad)
        visibility = View.GONE
    }
    private val qr = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = context.getString(R.string.report_qr_description)
    }
    private val message = text(18f, R.color.da_text)
    private val code = text(44f, R.color.da_text).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextIsSelectable(true)
        if (android.os.Build.VERSION.SDK_INT >= 21) letterSpacing = 0.12f
    }
    private val hint = text(15f, R.color.da_muted)
    private val progress = ProgressBar(context).apply { isIndeterminate = true; visibility = View.GONE }

    val root: View = ScrollView(context).apply {
        val content = LinearLayout(context).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = dp(24)
            setPadding(pad, dp(16), pad, dp(8))
        }
        qrFrame.addView(qr, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        content.addView(qrFrame)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        texts.addView(message, wrapWidth())
        texts.addView(code, wrapWidth().apply { topMargin = dp(12); bottomMargin = dp(4) })
        texts.addView(hint, wrapWidth().apply { topMargin = dp(8) })
        texts.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(16); gravity = Gravity.CENTER_HORIZONTAL })
        content.addView(texts, if (wide) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { MarginLayoutParamsCompat.setMarginStart(this, dp(24)) } else wrapWidth().apply { topMargin = dp(16) })
        addView(content)
    }

    /** The edge, in pixels, a QR code is drawn at so every module lands on whole pixels. */
    fun qrPixels(large: Boolean): Int = dp(if (large) 300 else 220)

    fun show(
        message: CharSequence?,
        code: String? = null,
        qr: Bitmap? = null,
        largeQr: Boolean = false,
        hint: CharSequence? = null,
        busy: Boolean = false,
    ) {
        set(this.message, message)
        set(this.code, code)
        set(this.hint, hint)
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        this.qr.setImageBitmap(qr)
        qrFrame.visibility = if (qr != null) View.VISIBLE else View.GONE
        val edge = qrPixels(largeQr) + dp(20)
        qrFrame.layoutParams = LinearLayout.LayoutParams(edge, edge).apply { gravity = Gravity.CENTER }
    }

    private fun set(view: TextView, text: CharSequence?) {
        view.text = text
        view.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun text(sizeSp: Float, color: Int) = TextView(context).apply {
        textSize = sizeSp
        setTextColor(ContextCompat.getColor(context, color))
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun wrapWidth() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun dp(value: Int) = (value * density + 0.5f).toInt()
}
