package com.andrerinas.openheadunit.utils.report

import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.WirelessStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Watches [states] for a new wireless failure, waits [waitMs] for the logs to fill in, and then
 * hands the failure to [send] unless wireless connected meanwhile.
 *
 * One report at a time: a failure found while one is waiting or uploading is covered by it.
 * [isOn] is asked before waiting, so with the setting off nothing waits and nothing is logged;
 * [send] makes every other check (sign-in, internet, rate limits) itself. Once [send] has begun it
 * is not cancelled, so an upload that reached GitHub is always counted.
 */
class AutoReportRunner(
    private val states: StateFlow<WirelessStatus.State>,
    private val scope: CoroutineScope,
    private val isOn: () -> Boolean,
    private val send: suspend (WirelessFailure) -> Unit,
    private val waitMs: Long = AutoReportPolicy.WAIT_MS,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val detector = AutoReportDetector()
    private val sending = AtomicBoolean(false)

    /** Touched only by the collecting coroutine. */
    @Volatile
    private var pending: Job? = null

    fun start(): Job = scope.launch {
        states.collect { state ->
            try {
                onState(state)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                AppLog.e("AutoReport: could not read a wireless change", e)
            }
        }
    }

    private fun onState(state: WirelessStatus.State) {
        when (val change = detector.next(state)) {
            AutoReportDetector.Change.None -> Unit
            AutoReportDetector.Change.Connected -> {
                val job = pending ?: return
                pending = null
                if (job.isActive && !sending.get()) {
                    AppLog.i("AutoReport: wireless connected before the report was due; not sending it")
                }
                // Cancels the wait only; an upload already under way finishes (see the class note).
                job.cancel()
            }
            is AutoReportDetector.Change.Failed -> {
                val failure = change.primary
                if (pending?.isActive == true) {
                    AppLog.i("AutoReport: %s noted; the report already on its way covers it", failure.name)
                    return
                }
                if (!isOn()) return
                AppLog.i("AutoReport: wireless failed (%s); sending a report in %d s unless it connects",
                    failure.name, waitMs / 1000)
                pending = scope.launch {
                    sleep(waitMs)
                    if (states.value.isConnected) return@launch
                    sending.set(true)
                    try {
                        withContext(NonCancellable) { send(failure) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.e("AutoReport: sending stopped", e)
                    } finally {
                        sending.set(false)
                    }
                }
            }
        }
    }
}
