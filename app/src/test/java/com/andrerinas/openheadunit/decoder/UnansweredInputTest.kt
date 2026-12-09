package com.andrerinas.openheadunit.decoder

import org.junit.Assert.assertEquals
import org.junit.Test

class UnansweredInputTest {
    private val tracker = UnansweredInput()

    @Test
    fun `nothing is waiting until a picture goes in`() {
        assertEquals(0L, tracker.waitedMs(5_000L))
        assertEquals(0, tracker.frames())
    }

    @Test
    fun `the first unanswered picture sets the clock and later ones only count`() {
        tracker.onInput(1_000L)
        tracker.onInput(1_033L)
        tracker.onInput(1_066L)
        assertEquals(2_000L, tracker.waitedMs(3_000L))
        assertEquals(3, tracker.frames())
    }

    @Test
    fun `any output clears what was waiting`() {
        tracker.onInput(1_000L)
        tracker.onInput(1_033L)
        tracker.onOutput()
        assertEquals(0L, tracker.waitedMs(9_000L))
        assertEquals(0, tracker.frames())
        tracker.onInput(9_500L)
        assertEquals(100L, tracker.waitedMs(9_600L))
        assertEquals(1, tracker.frames())
    }

    @Test
    fun `a new codec owes nothing for the last one`() {
        tracker.onInput(1_000L)
        tracker.forget()
        assertEquals(0L, tracker.waitedMs(4_000L))
        assertEquals(0, tracker.frames())
    }

    @Test
    fun `time zero is a time like any other and a clock that steps back never goes negative`() {
        tracker.onInput(0L)
        assertEquals(250L, tracker.waitedMs(250L))
        tracker.onOutput()
        tracker.onInput(500L)
        assertEquals(0L, tracker.waitedMs(400L))
    }
}
