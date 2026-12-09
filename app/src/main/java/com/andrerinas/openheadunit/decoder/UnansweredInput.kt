package com.andrerinas.openheadunit.decoder

/**
 * The pictures the codec has been handed and has not answered with any output yet: when the first
 * of them went in, and how many there are.
 *
 * The stall watchdog needs both to tell a decoder that has sat on its input from one that was
 * handed a frame a moment ago after a still screen; see [DecoderStallCausePolicy.classify]. Written
 * by the decoder's feed thread ([onInput]) and its output thread ([onOutput], [forget]) and read by
 * the output thread, so every method takes the lock. Clock-free: the caller passes the time.
 */
class UnansweredInput {
    private var firstMs = NONE
    private var count = 0

    /** A picture went into the codec, or the codec would not take it. */
    @Synchronized
    fun onInput(nowMs: Long) {
        if (firstMs == NONE) firstMs = nowMs
        if (count < Int.MAX_VALUE) count++
    }

    /** The codec gave an output buffer: whatever it was handed before, it is answering. */
    @Synchronized
    fun onOutput() {
        firstMs = NONE
        count = 0
    }

    /** The codec is a new one and owes nothing for what the last one was handed. */
    @Synchronized
    fun forget() = onOutput()

    /** How long the oldest unanswered picture has waited, or 0 when none is waiting. */
    @Synchronized
    fun waitedMs(nowMs: Long): Long = if (firstMs == NONE) 0L else (nowMs - firstMs).coerceAtLeast(0L)

    /** How many pictures are waiting. */
    @Synchronized
    fun frames(): Int = count

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}
