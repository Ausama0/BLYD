package com.andrerinas.openheadunit.hud

import android.content.Context
import android.os.Build
import java.util.concurrent.atomic.AtomicLong

/**
 * The "Map behind the wheel": Android Auto's own cluster map on the driver's display, as the
 * home screen and Settings see it. The drawing itself is [ClusterMapScreen]; this is where the
 * switch is, on whichever connection the phone arrives over (USB, Wi-Fi Direct, either hotspot):
 * nothing about the map depends on the route.
 */
internal object DashboardMap {

    /**
     * Whether this head unit can show the map at all: a BYD unit with its navigation outputs,
     * DiLink 5.0 (whose dashboard layers only exist once the firmware has made them), or any unit
     * with a dashboard display in sight. The same rule Settings always used.
     */
    fun available(context: Context): Boolean =
        BydNavigationOutputs.available(context) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP &&
                (DiLink50.onThisUnit || ClusterMapScreen.findDisplay(context) != null))

    /** What the switch's line says. */
    enum class State { OFF, ON, ON_FROM_NEXT_CONNECTION }

    /**
     * [announced] is what the session that is up told the phone about the dashboard: null with no
     * session, or before it has answered the phone. The phone is told once per connection, so a
     * session that began without the map cannot get it; the switch then counts from the next one.
     */
    fun state(enabled: Boolean, announced: Boolean?): State = when {
        !enabled -> State.OFF
        announced == false -> State.ON_FROM_NEXT_CONNECTION
        else -> State.ON
    }

    /** What turning the switch does at once. */
    enum class Effect { NOTHING, SHOW_NOW, HIDE_NOW }

    /**
     * Off takes the map off the driver's display now (the phone goes on sending it until the
     * session ends, into nothing). On brings it back only in a session that has the stream. With
     * no session, or one that has not answered the phone yet, the connection's own start opens it.
     */
    fun effect(enabled: Boolean, announced: Boolean?): Effect = when {
        !enabled -> Effect.HIDE_NOW
        announced == true -> Effect.SHOW_NOW
        else -> Effect.NOTHING
    }

    /**
     * Applies a switch that was just turned. Main thread: it opens or closes a window.
     * Returns what the line under the switch should say now.
     */
    fun onSwitched(context: Context, enabled: Boolean, announced: Boolean?): State {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            when (effect(enabled, announced)) {
                Effect.SHOW_NOW -> ClusterMapScreen.show(context.applicationContext)
                Effect.HIDE_NOW -> {
                    ClusterMapScreen.dismiss()
                    if (announced == true) Session.window("closed with the switch")
                }
                Effect.NOTHING -> Unit
            }
        }
        return state(enabled, announced)
    }

    /**
     * What the last connection did about the dashboard, for the report. A car is the only place
     * the map can be seen and the report is all that comes back from one; a long drive pushes the
     * start of its session out of the report's log, and that is where all of this is said.
     * Written by the session's threads and the main thread, read by the report.
     */
    object Session {
        @Volatile private var announced: Boolean? = null
        @Volatile private var streamOpened = false
        @Volatile private var askedToDraw = false
        @Volatile private var window: String? = null
        private val pictures = AtomicLong()

        /** A session answered the phone's service discovery, with or without the dashboard in it. */
        fun began(announced: Boolean) {
            this.announced = announced
            streamOpened = false
            askedToDraw = false
            // BLYD's screen opens the map as it starts, before the session has answered the phone.
            window = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) ClusterMapScreen.outcome else null
            pictures.set(0)
        }

        /** The phone set up the dashboard's video stream. */
        fun streamOpened() { streamOpened = true }

        /** BLYD told the phone to draw on the dashboard, which it holds back until the main screen streams. */
        fun askedToDraw() { askedToDraw = true }

        /** A dashboard picture arrived. */
        fun picture() { pictures.incrementAndGet() }

        /** Where the map's window is, or why there is none. */
        fun window(what: String) { window = what }

        fun describe(): String = describe(announced, streamOpened, askedToDraw, pictures.get(), window)

        /** Pure, so it is unit-tested. Each step only happens after the one before it. */
        fun describe(announced: Boolean?, streamOpened: Boolean, askedToDraw: Boolean, pictures: Long, window: String?): String =
            when (announced) {
                null -> "no connection since BLYD was opened"
                false -> "the phone was not told about the dashboard (the switch was off when it connected)"
                true -> "the phone was told about the dashboard; it opened the dashboard stream=${yesNo(streamOpened)}; " +
                    "BLYD asked it to draw there=${yesNo(askedToDraw)}; pictures received=$pictures; " +
                    "window=${window ?: "not opened"}"
            }

        private fun yesNo(value: Boolean) = if (value) "yes" else "no"
    }
}
