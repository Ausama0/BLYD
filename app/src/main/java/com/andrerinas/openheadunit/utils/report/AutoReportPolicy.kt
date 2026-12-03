package com.andrerinas.openheadunit.utils.report

import com.andrerinas.openheadunit.utils.WirelessStatus
import com.andrerinas.openheadunit.utils.WirelessStatus.Problem
import com.andrerinas.openheadunit.utils.WirelessStatus.Step
import com.andrerinas.openheadunit.utils.WirelessStatus.StepState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The rules for automatic reports: which wireless failures count, how long to wait for the logs,
 * and what the gist is called. No Android here, so all of it can be tested on a computer.
 */
object AutoReportPolicy {
    /** How long after a failure the report is built, so the log lines that explain it are in. */
    const val WAIT_MS = 25_000L

    /** The problems that mean wireless failed. The rest (Bluetooth off, a permission) are the driver's to fix. */
    val WATCHED: Set<Problem> = setOf(
        Problem.NO_NETWORK_FOR_PHONE,
        Problem.PHONE_JOIN_FAILED,
        Problem.PHONE_NEVER_CONNECTED,
        Problem.WIFI_DIRECT_CREATE_FAILED,
        Problem.WIFI_DIRECT_OTHER_APP,
        Problem.APP_HOTSPOT_REFUSED,
        Problem.APP_HOTSPOT_BLOCKED,
        Problem.CAR_HOTSPOT_OFF,
    )

    fun description(now: Date, failure: String, model: String, zone: TimeZone = TimeZone.getDefault()): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = zone }.format(now)
        return "BLYD automatic report $time ${failure.trim()} ${model.trim()}".trim()
    }
}

/** A session is up over Wi-Fi. */
internal val WirelessStatus.State.isConnected: Boolean
    get() = steps[Step.CONNECTED] == StepState.OK

/** One wireless failure worth a report. Equal failures are reported once until wireless connects. */
sealed class WirelessFailure {
    abstract val name: String

    data class StepFailed(val step: Step) : WirelessFailure() {
        override val name: String get() = "step ${step.name} failed"
    }

    data class ProblemRaised(val problem: Problem) : WirelessFailure() {
        override val name: String get() = problem.name
    }
}

/**
 * Finds the wireless failures that are new in each state of [WirelessStatus.state].
 *
 * New means a step that turned FAILED, or a [AutoReportPolicy.WATCHED] problem that appeared, since
 * the state before. A failure already found is not found again (a retry that fails the same way is
 * the same report) until wireless connects, which starts over.
 */
class AutoReportDetector {
    sealed class Change {
        object None : Change()
        /** Wireless is connected: any report still waiting is not needed. */
        object Connected : Change()
        /** [failures] are new; the first is the most telling (a named problem before a bare step). */
        data class Failed(val failures: List<WirelessFailure>) : Change() {
            val primary: WirelessFailure get() = failures.first()
        }
    }

    private var previous = WirelessStatus.State()
    private val seen = HashSet<WirelessFailure>()

    @Synchronized
    fun next(state: WirelessStatus.State): Change {
        val before = previous
        previous = state
        if (state.isConnected) {
            seen.clear()
            return Change.Connected
        }
        val found = ArrayList<WirelessFailure>()
        state.problems
            .filter { it in AutoReportPolicy.WATCHED && it !in before.problems }
            .forEach { found.add(WirelessFailure.ProblemRaised(it)) }
        Step.values()
            // LISTENING fails when the car's Bluetooth is simply off or a permission is missing,
            // which the checklist already explains; a report then is noise, not evidence.
            .filter { it != Step.LISTENING }
            .filter { state.steps[it] == StepState.FAILED && before.steps[it] != StepState.FAILED }
            .forEach { found.add(WirelessFailure.StepFailed(it)) }
        val fresh = found.filter { seen.add(it) }
        return if (fresh.isEmpty()) Change.None else Change.Failed(fresh)
    }
}

/**
 * At most one automatic report every [MIN_GAP_MS] and [PER_DAY] in any 24 hours. [times] are the
 * wall-clock times of the reports sent; a time ahead of now means the clock went back (a head unit
 * that had not set its clock yet) and is dropped rather than blocking reports until it comes round.
 */
object AutoReportRateLimit {
    const val MIN_GAP_MS = 15 * 60_000L
    const val PER_DAY = 6
    const val DAY_MS = 24 * 60 * 60_000L

    fun recent(times: List<Long>, now: Long): List<Long> = times.filter { it <= now && now - it < DAY_MS }.sorted()

    fun allows(times: List<Long>, now: Long): Boolean {
        val recent = recent(times, now)
        return recent.size < PER_DAY && recent.none { now - it < MIN_GAP_MS }
    }

    /** [times] with a report sent at [now] added, keeping only what still counts. */
    fun record(times: List<Long>, now: Long): List<Long> = (recent(times, now) + now).takeLast(PER_DAY)
}
