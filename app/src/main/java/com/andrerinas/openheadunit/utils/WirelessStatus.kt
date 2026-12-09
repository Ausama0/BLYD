package com.andrerinas.openheadunit.utils

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the home screen's wireless checklist shows: how far the current wireless attempt has got,
 * and the problems standing in its way, in words a driver can act on.
 *
 * Before this the only record was the log, which on a car meant exporting a report and
 * photographing the screen to find out which step stopped. Every part of the wireless route reports
 * here (the Bluetooth handshake, the Wi-Fi Direct group, the hotspots, the TCP session), and the
 * home screen collects [state]. Thread-safe: callers are on the main thread, Binder threads and
 * coroutines alike.
 *
 * Steps are tracked one by one, not as a ladder: a phone can open the Bluetooth channel before any
 * network exists (seen on a Sealion 06), so one step succeeding says nothing about the others.
 */
object WirelessStatus {

    /** The steps of a native wireless connection, in the order the checklist lists them. */
    enum class Step {
        /** This unit's Bluetooth listener for Android Auto is open. */
        LISTENING,
        /** A Wi-Fi network exists whose details can be handed to the phone. */
        NETWORK_READY,
        /** The phone opened the Android Auto channel over Bluetooth. */
        PHONE_ANSWERED,
        /** The phone was given the details and says it joined. */
        PHONE_JOINED,
        /** Android Auto's session reached this unit over Wi-Fi. */
        CONNECTED,
    }

    enum class StepState { PENDING, OK, FAILED }

    /**
     * Something that stops wireless, with a fix the driver can apply. The text for each lives in
     * res/values/strings_wireless_status.xml (and its translations); [WirelessStatusText] maps them.
     */
    enum class Problem {
        BLUETOOTH_OFF,
        BLUETOOTH_PERMISSION,
        LOCATION_OFF,
        LOCATION_PERMISSION,
        NEARBY_PERMISSION,
        WIFI_OFF,
        WIFI_DIRECT_UNAVAILABLE,
        WIFI_DIRECT_OTHER_APP,
        WIFI_DIRECT_CREATE_FAILED,
        CAR_HOTSPOT_OFF,
        CAR_HOTSPOT_NOT_SAVED,
        APP_HOTSPOT_REFUSED,
        APP_HOTSPOT_BLOCKED,
        NO_NETWORK_FOR_PHONE,
        PHONE_JOIN_FAILED,
        PHONE_NEVER_CONNECTED,
        WIRELESS_OFF_IN_SETTINGS,
    }

    /**
     * Something that does not stop wireless but makes it worse, with a fix the driver can apply.
     * Shown under the steps when no [Problem] is, with a button of its own ([WirelessStatusText]).
     */
    enum class Advice {
        /**
         * The car's own Wi-Fi is joined to a 2.4 GHz network, which keeps the network BLYD made on
         * that channel ([CarWifiStation]).
         */
        CAR_WIFI_ON_24GHZ,
    }

    data class State(
        val steps: Map<Step, StepState> = Step.values().associateWith { StepState.PENDING },
        /** Active problems, oldest first. The checklist shows the first; the report lists all. */
        val problems: List<Problem> = emptyList(),
        /** elapsedRealtime() of the last change. */
        val updatedAt: Long = 0L,
        /**
         * Which network BLYD made and on which band, e.g. "Wi-Fi Direct · 5 GHz (5180 MHz)". Shown
         * under "Wi-Fi network ready", because the band decides how smooth the picture can be.
         */
        val networkDetail: String? = null,
        /** Advice learned from that network; see [setNetworkDetail] for how long it stays. */
        val advice: Advice? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** A new arming of the wireless route: every step pending again, problems kept. */
    fun resetSteps() = _state.update {
        it.copy(steps = Step.values().associateWith { StepState.PENDING }, updatedAt = now())
    }

    /** [step] succeeded; the problems that blocked it are over. */
    fun ok(step: Step) = set(step, StepState.OK, clearFor = step)

    /** [step] has to happen again (e.g. the network it had went away). */
    fun pending(step: Step) = set(step, StepState.PENDING, clearFor = null)

    /** [step] failed, because of [problem] when one is known. */
    fun failed(step: Step, problem: Problem? = null) = _state.update { s ->
        val steps = s.steps.toMutableMap().apply { put(step, StepState.FAILED) }
        val problems = if (problem != null && problem !in s.problems) s.problems + problem else s.problems
        s.copy(steps = steps, problems = problems, updatedAt = now())
    }

    /** A session is up over Wi-Fi: every step happened, and nothing stands in the way. */
    fun connected() = _state.update {
        State(steps = Step.values().associateWith { StepState.OK }, problems = emptyList(), updatedAt = now(),
            networkDetail = it.networkDetail, advice = it.advice)
    }

    /**
     * What network the phone is given, or null when there is none. A network says for itself
     * whether [advice] applies to it. With the network gone, the advice it gave stays: it is
     * about the car's own Wi-Fi, which is still joined where it was, and ending Android Auto
     * takes the network down just as the driver comes back to the screen that shows the advice.
     * It ends with the next network that does not earn it, or with [clearAdvice].
     */
    fun setNetworkDetail(detail: String?, advice: Advice? = null) = _state.update { s ->
        val kept = if (detail == null) s.advice else advice
        if (s.networkDetail == detail && s.advice == kept) s
        else s.copy(networkDetail = detail, advice = kept, updatedAt = now())
    }

    /** What the advice was about is over: the home screen saw the car's own Wi-Fi change. */
    fun clearAdvice() = _state.update { s ->
        if (s.advice == null) s else s.copy(advice = null, updatedAt = now())
    }

    /** Raise [problem] without saying which step it stopped. Repeats are ignored. */
    fun report(problem: Problem) = _state.update { s ->
        if (problem in s.problems) s else s.copy(problems = s.problems + problem, updatedAt = now())
    }

    /** [problem] is over. */
    fun clear(problem: Problem) = _state.update { s ->
        if (problem !in s.problems) s else s.copy(problems = s.problems - problem, updatedAt = now())
    }

    /** Replace the problems a preflight check owns with what it just found. */
    fun replacePreflight(found: Collection<Problem>) = _state.update { s ->
        val kept = s.problems.filterNot { it in PREFLIGHT }
        val merged = kept + found.filter { it !in kept }.distinct()
        if (merged == s.problems) s else s.copy(problems = merged, updatedAt = now())
    }

    /** The problems [WirelessPreflight] decides; everything else is raised by the route itself. */
    val PREFLIGHT: Set<Problem> = setOf(
        Problem.BLUETOOTH_OFF, Problem.BLUETOOTH_PERMISSION, Problem.LOCATION_OFF,
        Problem.LOCATION_PERMISSION, Problem.NEARBY_PERMISSION, Problem.WIFI_OFF,
        Problem.CAR_HOTSPOT_NOT_SAVED, Problem.WIRELESS_OFF_IN_SETTINGS,
    )

    /** The step a route problem blocks, so that step succeeding clears it. */
    internal fun stepOf(problem: Problem): Step? = when (problem) {
        Problem.BLUETOOTH_OFF, Problem.BLUETOOTH_PERMISSION -> Step.LISTENING
        Problem.WIFI_DIRECT_OTHER_APP, Problem.WIFI_DIRECT_CREATE_FAILED, Problem.WIFI_DIRECT_UNAVAILABLE,
        Problem.CAR_HOTSPOT_OFF,
        Problem.APP_HOTSPOT_REFUSED, Problem.APP_HOTSPOT_BLOCKED, Problem.NO_NETWORK_FOR_PHONE -> Step.NETWORK_READY
        Problem.PHONE_JOIN_FAILED -> Step.PHONE_JOINED
        Problem.PHONE_NEVER_CONNECTED -> Step.CONNECTED
        else -> null
    }

    private fun set(step: Step, value: StepState, clearFor: Step?) = _state.update { s ->
        if (s.steps[step] == value && clearFor == null) return@update s
        val steps = s.steps.toMutableMap().apply { put(step, value) }
        val problems = if (clearFor == null) s.problems
            else s.problems.filterNot { stepOf(it) == clearFor && it !in PREFLIGHT }
        s.copy(steps = steps, problems = problems, updatedAt = now())
    }

    /** For tests: back to the initial state. */
    internal fun resetForTest() { _state.value = State() }

    private fun now() = try { SystemClock.elapsedRealtime() } catch (e: Throwable) { 0L }
}
