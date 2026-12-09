package com.andrerinas.openheadunit.hud

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.protocol.messages.ClusterDisplayServices
import com.andrerinas.openheadunit.utils.AppLog

/**
 * A test picture on the display behind the wheel, with no phone in it.
 *
 * The map needs three things to be seen: the phone has to send it (it does only while a route is
 * being navigated), BLYD has to get a window on the dashboard's display, and the dashboard has to
 * show that display. A car's report tells the first two. The third is only ever seen from the
 * driver's seat, and on the first DiLink 5.0 car (2026-12-08) the phone sent nothing, so nobody
 * has yet seen whether that dashboard shows BLYD's window at all; on a Tang L it showed nothing
 * with the phone streaming (upstream #64). This puts a picture there through the very window the
 * map would get ([ClusterMapScreen.openOn]), in the very place the map would be drawn, and the
 * screen that started it asks the driver whether it is there.
 *
 * It covers what the map covers and no more: the whole layer where the map fills it, and only the
 * map's side window where the rest of the layer shows the car's own dashboard.
 */
@RequiresApi(Build.VERSION_CODES.LOLLIPOP)
internal class ClusterTestPicture private constructor(
    context: Context,
    display: Display,
    private val sideWindow: ClusterMapConfig.Window?,
    private val block: ClusterTestCard.Box,
    private val line: String,
) : Presentation(context, display) {

    sealed class Outcome {
        /** [where] reads "APP on 3:name (1920x720)". */
        data class Shown(val where: String) : Outcome()
        data class NoDisplay(val displays: String) : Outcome()
        data class Refused(val where: String) : Outcome()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(context)
        val card = Card(context, block, line)
        val side = sideWindow
        if (side != null) {
            // As the map does it: the rest of the layer stays clear for the car's own dashboard.
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            root.setBackgroundColor(Color.TRANSPARENT)
            root.addView(card, FrameLayout.LayoutParams(side.width, side.height, Gravity.TOP or Gravity.START).apply {
                leftMargin = side.left
                topMargin = side.top
            })
        } else {
            root.setBackgroundColor(Color.BLACK)
            root.addView(card, FrameLayout.LayoutParams(-1, -1))
        }
        setContentView(root)
    }

    /**
     * The card: a blue field no dashboard draws by itself, a yellow edge with a number in each
     * corner (how much of the layer the dashboard shows can then be said in a word), and the name
     * in a frame where the route would be.
     */
    private class Card(context: Context, private val block: ClusterTestCard.Box, private val line: String) : View(context) {
        private val field = Paint().apply { color = FIELD }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = EDGE }
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
        private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = EDGE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            canvas.drawRect(0f, 0f, w, h, field)

            val stroke = (h / 60f).coerceAtLeast(4f)
            edge.strokeWidth = stroke
            canvas.drawRect(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2, edge)

            number.textSize = h / 9f
            val inset = stroke + number.textSize * 0.75f
            val rise = number.textSize * 0.35f
            canvas.drawText("1", inset, inset + rise, number)
            canvas.drawText("2", w - inset, inset + rise, number)
            canvas.drawText("3", inset, h - inset + rise, number)
            canvas.drawText("4", w - inset, h - inset + rise, number)

            val left = block.left * w
            val top = block.top * h
            val right = block.right * w
            val bottom = block.bottom * h
            val blockWidth = right - left
            val blockHeight = bottom - top
            frame.strokeWidth = stroke / 2
            val corner = blockHeight / 12f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                canvas.drawRoundRect(left, top, right, bottom, corner, corner, frame)
            }
            val centre = (left + right) / 2

            words.typeface = Typeface.DEFAULT_BOLD
            words.textSize = fitted(NAME, blockHeight * 0.30f, blockWidth * 0.86f)
            canvas.drawText(NAME, centre, top + blockHeight * 0.54f, words)

            words.typeface = Typeface.DEFAULT
            words.textSize = fitted(line, blockHeight * 0.115f, blockWidth * 0.86f)
            canvas.drawText(line, centre, top + blockHeight * 0.78f, words)
        }

        /** [wanted] text size, or the largest below it at which [text] is no wider than [room]. */
        private fun fitted(text: String, wanted: Float, room: Float): Float {
            words.textSize = wanted
            val width = words.measureText(text)
            return if (width <= room || width <= 0f) wanted else wanted * room / width
        }
    }

    companion object {
        private const val NAME = "BLYD"
        private const val FIELD = 0xFF0D47A1.toInt()
        private const val EDGE = 0xFFFFD600.toInt()

        private var current: ClusterTestPicture? = null

        /**
         * Puts the picture up. Main thread. [context] is the screen that asks: where the firmware
         * accepts no other window, the picture is that screen's own, as the map's would be.
         */
        fun show(context: Context): Outcome {
            dismiss()
            val display = ClusterMapScreen.findDisplay(context) ?: run {
                val displays = ClusterMapScreen.describeDisplays(context)
                AppLog.w("Dashboard test picture: no dashboard display among $displays")
                return Outcome.NoDisplay(displays)
            }
            val settings = App.provide(context).settings
            val profile = ClusterDisplayServices.profile(context, settings)
            val side = ClusterDisplayServices.window(context, settings)?.takeIf { !it.fullMap }
            val line = context.getString(R.string.dashboard_test_title)
            val size = Point().also {
                @Suppress("DEPRECATION")
                display.getRealSize(it)
            }
            val name = "${display.displayId}:${display.name} (${size.x}x${size.y})"
            val opened = ClusterMapScreen.openOn(context, display, "Dashboard test picture") {
                ClusterTestPicture(it, display, side, ClusterTestCard.block(profile, side != null), line)
            } ?: run {
                AppLog.w("Dashboard test picture: every window was refused on $name")
                return Outcome.Refused(name)
            }
            current = opened.first
            val where = "${opened.second} on $name"
            AppLog.i("Dashboard test picture: shown as $where" +
                (side?.let { ", in the map's window $it" } ?: ", across the whole layer"))
            return Outcome.Shown(where)
        }

        /** Takes the picture down. Safe to call when none is up. */
        fun dismiss() {
            current?.let { runCatching { it.dismiss() } }
            current = null
        }
    }
}
