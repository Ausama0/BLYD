package com.andrerinas.openheadunit.utils.report

import com.andrerinas.openheadunit.utils.WirelessStatus
import com.andrerinas.openheadunit.utils.WirelessStatus.Problem
import com.andrerinas.openheadunit.utils.WirelessStatus.Step
import com.andrerinas.openheadunit.utils.WirelessStatus.StepState
import com.andrerinas.openheadunit.utils.report.AutoReportDetector.Change
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoReportDetectorTest {
    private val detector = AutoReportDetector()

    private fun names(change: Change) = (change as Change.Failed).failures.map { it.name }

    @Test fun theListedProblemsAreTheWatchedOnes() {
        assertEquals(
            setOf(
                Problem.NO_NETWORK_FOR_PHONE, Problem.PHONE_JOIN_FAILED, Problem.PHONE_NEVER_CONNECTED,
                Problem.WIFI_DIRECT_CREATE_FAILED, Problem.WIFI_DIRECT_OTHER_APP, Problem.APP_HOTSPOT_REFUSED,
                Problem.APP_HOTSPOT_BLOCKED, Problem.CAR_HOTSPOT_OFF,
            ),
            AutoReportPolicy.WATCHED,
        )
    }

    @Test fun theFirstQuietStateIsNothing() {
        assertEquals(Change.None, detector.next(state()))
    }

    @Test fun bluetoothNotListeningIsNotReported() {
        detector.next(state())
        assertEquals(Change.None, detector.next(state(failed = setOf(Step.LISTENING))))
    }

    @Test fun aStepTurningFailedIsAFailure() {
        detector.next(state())
        val change = detector.next(state(failed = setOf(Step.NETWORK_READY)))
        assertEquals(Change.Failed(listOf(WirelessFailure.StepFailed(Step.NETWORK_READY))), change)
        assertEquals("step NETWORK_READY failed", (change as Change.Failed).primary.name)
    }

    @Test fun eachWatchedProblemAppearingIsAFailure() {
        for (problem in AutoReportPolicy.WATCHED) {
            val fresh = AutoReportDetector()
            fresh.next(state())
            assertEquals(listOf(problem.name), names(fresh.next(state(problems = listOf(problem)))))
        }
    }

    @Test fun otherProblemsAreNotFailures() {
        val others = Problem.values().filter { it !in AutoReportPolicy.WATCHED }
        assertTrue(Problem.BLUETOOTH_OFF in others && Problem.WIFI_OFF in others)
        assertEquals(Change.None, detector.next(state(problems = others)))
    }

    @Test fun aStepAndItsProblemTogetherAreOneChangeNamedByTheProblem() {
        val change = detector.next(state(failed = setOf(Step.PHONE_JOINED), problems = listOf(Problem.PHONE_JOIN_FAILED)))
        assertEquals(listOf("PHONE_JOIN_FAILED", "step PHONE_JOINED failed"), names(change))
        assertEquals("PHONE_JOIN_FAILED", (change as Change.Failed).primary.name)
    }

    @Test fun aFailureThatStandsIsNotNewOnTheNextChange() {
        detector.next(state(failed = setOf(Step.NETWORK_READY), problems = listOf(Problem.NO_NETWORK_FOR_PHONE), at = 1))
        // Something else changes (the preflight finds Wi-Fi off) while the failure still stands.
        val next = state(failed = setOf(Step.NETWORK_READY), problems = listOf(Problem.NO_NETWORK_FOR_PHONE, Problem.WIFI_OFF), at = 2)
        assertEquals(Change.None, detector.next(next))
    }

    @Test fun theSameFailureIsNotRepeatedUntilWirelessConnects() {
        val joinFailed = state(failed = setOf(Step.PHONE_JOINED), problems = listOf(Problem.PHONE_JOIN_FAILED))
        assertTrue(detector.next(joinFailed) is Change.Failed)
        // The route arms again (steps pending, problems kept) and the phone fails to join again.
        assertEquals(Change.None, detector.next(state(problems = listOf(Problem.PHONE_JOIN_FAILED))))
        assertEquals(Change.None, detector.next(joinFailed))
        // The problem clears, then comes back.
        assertEquals(Change.None, detector.next(state()))
        assertEquals(Change.None, detector.next(joinFailed))
    }

    @Test fun aDifferentFailureIsStillNew() {
        detector.next(state(failed = setOf(Step.NETWORK_READY), problems = listOf(Problem.NO_NETWORK_FOR_PHONE)))
        val change = detector.next(state(
            failed = setOf(Step.NETWORK_READY, Step.CONNECTED),
            problems = listOf(Problem.NO_NETWORK_FOR_PHONE, Problem.PHONE_NEVER_CONNECTED),
        ))
        assertEquals(listOf("PHONE_NEVER_CONNECTED", "step CONNECTED failed"), names(change))
    }

    @Test fun connectingStartsOver() {
        val joinFailed = state(failed = setOf(Step.PHONE_JOINED), problems = listOf(Problem.PHONE_JOIN_FAILED))
        assertTrue(detector.next(joinFailed) is Change.Failed)
        assertEquals(Change.Connected, detector.next(connected()))
        // The session ends and the route arms again: all pending, nothing failed yet.
        assertEquals(Change.None, detector.next(state()))
        assertEquals(listOf("PHONE_JOIN_FAILED", "step PHONE_JOINED failed"), names(detector.next(joinFailed)))
    }

    @Test fun nothingIsAFailureWhileConnected() {
        val connectedWithProblem = connected().copy(problems = listOf(Problem.APP_HOTSPOT_BLOCKED))
        assertEquals(Change.Connected, detector.next(connectedWithProblem))
    }

    companion object {
        fun state(
            failed: Set<Step> = emptySet(),
            ok: Set<Step> = emptySet(),
            problems: List<Problem> = emptyList(),
            at: Long = 0L,
        ) = WirelessStatus.State(
            steps = Step.values().associateWith {
                when (it) {
                    in failed -> StepState.FAILED
                    in ok -> StepState.OK
                    else -> StepState.PENDING
                }
            },
            problems = problems,
            updatedAt = at,
        )

        fun connected(at: Long = 0L) = state(ok = Step.values().toSet(), at = at)
    }
}
