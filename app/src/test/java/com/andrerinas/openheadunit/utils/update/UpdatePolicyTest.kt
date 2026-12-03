package com.andrerinas.openheadunit.utils.update

import com.andrerinas.openheadunit.utils.update.UpdatePolicy.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val hour = 60L * 60L * 1000L

    // --- The debug-build guard ---

    @Test
    fun `a test build never installs a release itself`() {
        assertTrue(UpdatePolicy.isTestBuild("com.blyd.auto.test", "1.0.3-test"))
        assertFalse(UpdatePolicy.canInstallItself("com.blyd.auto.test", "1.0.3-test", 32))
        // Either mark is enough.
        assertFalse(UpdatePolicy.canInstallItself("com.blyd.auto.test", "1.0.3", 32))
        assertFalse(UpdatePolicy.canInstallItself("com.blyd.auto", "1.0.3-test", 32))
    }

    @Test
    fun `a release build installs updates itself from Android 5_0`() {
        assertFalse(UpdatePolicy.isTestBuild("com.blyd.auto", "1.0.3"))
        assertTrue(UpdatePolicy.canInstallItself("com.blyd.auto", "1.0.3", 32))
        assertTrue(UpdatePolicy.canInstallItself("com.blyd.auto", "1.0.3", 21))
        assertFalse(UpdatePolicy.canInstallItself("com.blyd.auto", "1.0.3", 19))
    }

    @Test
    fun `a release APK is another app to a test build`() {
        // Even past the guard, the package check refuses it.
        assertEquals(Verdict.OTHER_APP, UpdatePolicy.judge("com.blyd.auto.test", 4, "com.blyd.auto", 5, false))
    }

    // --- Checking the downloaded APK ---

    @Test
    fun `a newer APK of the same app with the same key is accepted`() {
        assertEquals(Verdict.OK, UpdatePolicy.judge("com.blyd.auto", 4, "com.blyd.auto", 5, true))
    }

    @Test
    fun `another package is refused`() {
        assertEquals(Verdict.OTHER_APP, UpdatePolicy.judge("com.blyd.auto", 4, "com.shihab.diauto", 9, true))
    }

    @Test
    fun `the same or an older versionCode is refused`() {
        assertEquals(Verdict.NOT_NEWER, UpdatePolicy.judge("com.blyd.auto", 4, "com.blyd.auto", 4, true))
        assertEquals(Verdict.NOT_NEWER, UpdatePolicy.judge("com.blyd.auto", 4, "com.blyd.auto", 3, true))
    }

    @Test
    fun `another signing key is refused`() {
        assertEquals(Verdict.OTHER_SIGNER, UpdatePolicy.judge("com.blyd.auto", 4, "com.blyd.auto", 5, false))
    }

    @Test
    fun `an unreadable file is not an APK`() {
        assertEquals(Verdict.NOT_AN_APK, UpdatePolicy.judge("com.blyd.auto", 4, null, 0, false))
        assertEquals(Verdict.NOT_AN_APK, UpdatePolicy.judge("com.blyd.auto", 4, "", 0, false))
    }

    @Test
    fun `signers must be the installed key`() {
        assertTrue(UpdatePolicy.signersMatch(setOf("A"), setOf("A"), setOf("A")))
        assertFalse(UpdatePolicy.signersMatch(setOf("A"), setOf("B"), setOf("B")))
        assertFalse(UpdatePolicy.signersMatch(emptySet(), setOf("A"), setOf("A")))
        assertFalse(UpdatePolicy.signersMatch(setOf("A"), emptySet(), emptySet()))
    }

    @Test
    fun `a key rotated from the installed key is accepted`() {
        assertTrue(UpdatePolicy.signersMatch(setOf("A"), setOf("B"), setOf("A", "B")))
    }

    @Test
    fun `several signers must all be the same`() {
        assertTrue(UpdatePolicy.signersMatch(setOf("A", "B"), setOf("B", "A"), setOf("A", "B")))
        assertFalse(UpdatePolicy.signersMatch(setOf("A", "B"), setOf("A"), setOf("A", "B")))
        assertFalse(UpdatePolicy.signersMatch(setOf("A"), setOf("A", "C"), setOf("A", "C")))
    }

    // --- Automatic checks ---

    @Test
    fun `an automatic check is due every 12 hours`() {
        val last = 1_796_220_189_000L
        assertTrue(UpdatePolicy.isDue(0L, last))
        assertFalse(UpdatePolicy.isDue(last, last))
        assertFalse(UpdatePolicy.isDue(last, last + 12 * hour - 1))
        assertTrue(UpdatePolicy.isDue(last, last + 12 * hour))
        assertTrue(UpdatePolicy.isDue(last, last + 48 * hour))
    }

    @Test
    fun `a clock that went backwards makes a check due`() {
        val last = 1_796_220_189_000L
        assertTrue(UpdatePolicy.isDue(last, last - hour))
    }

    // --- Retry steps and logging ---

    @Test
    fun `try again repeats the step that failed`() {
        assertEquals(UpdateFailure.Step.DOWNLOAD, UpdateFailure.CHECKSUM_MISMATCH.retry)
        assertEquals(UpdateFailure.Step.DOWNLOAD, UpdateFailure.DOWNLOAD_FAILED.retry)
        assertEquals(UpdateFailure.Step.INSTALL, UpdateFailure.INSTALL_FAILED.retry)
        assertEquals(UpdateFailure.Step.CHECK, UpdateFailure.OTHER_SIGNER.retry)
        assertEquals(UpdateFailure.Step.CHECK, UpdateFailure.UNREACHABLE.retry)
    }

    @Test
    fun `update log lines never carry words reports must not contain`() {
        val line = UpdateLog.scrub("Update: Token PASSWORD passphrase psk payload hex HexDigest")
        assertFalse(line, Regex("(?i)password|passphrase|psk|token|payload|hex").containsMatchIn(line))
        assertTrue(line.startsWith("Update: "))
    }
}
