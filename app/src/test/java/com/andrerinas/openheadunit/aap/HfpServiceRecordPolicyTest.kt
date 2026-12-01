package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HfpServiceRecordPolicyTest {

    @Test
    fun `an adapter that already advertises Hands-Free gets no stand-in`() {
        val uuids = listOf(
            "0000110a-0000-1000-8000-00805f9b34fb", // A2DP source
            "0000111E-0000-1000-8000-00805F9B34FB", // Hands-Free, upper case as some stacks print it
        )
        assertFalse(HfpServiceRecordPolicy.shouldRegisterDummyHfp(uuids))
    }

    @Test
    fun `an adapter without Hands-Free gets the stand-in`() {
        val uuids = listOf("0000110b-0000-1000-8000-00805f9b34fb", "0000111f-0000-1000-8000-00805f9b34fb")
        assertTrue(HfpServiceRecordPolicy.shouldRegisterDummyHfp(uuids))
    }

    @Test
    fun `an unreadable adapter keeps the old behaviour and gets the stand-in`() {
        assertTrue(HfpServiceRecordPolicy.shouldRegisterDummyHfp(null))
    }

    @Test
    fun `an adapter with no records at all gets the stand-in`() {
        assertTrue(HfpServiceRecordPolicy.shouldRegisterDummyHfp(emptyList()))
    }
}
