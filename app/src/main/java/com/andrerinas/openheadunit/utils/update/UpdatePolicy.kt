package com.andrerinas.openheadunit.utils.update

/** The rules of in-app updates, kept free of Android so they can be tested on their own. */
object UpdatePolicy {
    /** Automatic checks run at most this often. */
    const val CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L

    /** PackageInstaller sessions exist from Android 5.0. */
    const val MIN_SDK_SELF_INSTALL = 21

    /** Debug builds are `com.blyd.auto.test`, versionName "1.0.3-test", signed with another key. */
    const val TEST_PACKAGE_SUFFIX = ".test"
    const val TEST_VERSION_SUFFIX = "-test"

    fun isTestBuild(applicationId: String, versionName: String): Boolean =
        applicationId.trim().endsWith(TEST_PACKAGE_SUFFIX) ||
            versionName.trim().endsWith(TEST_VERSION_SUFFIX)

    /**
     * Whether this build may download and install a release APK itself. A test build never may:
     * the release is another package signed with another key, so it could only fail (or worse,
     * install next to it). It points to the download page instead, as does Android before 5.0.
     */
    fun canInstallItself(applicationId: String, versionName: String, sdkInt: Int): Boolean =
        !isTestBuild(applicationId, versionName) && sdkInt >= MIN_SDK_SELF_INSTALL

    /**
     * Whether an automatic check is due. A clock that went backwards (head units often boot with a
     * wrong date) makes it due rather than silencing checks until the date catches up.
     */
    fun isDue(lastCheckMs: Long, nowMs: Long, intervalMs: Long = CHECK_INTERVAL_MS): Boolean =
        lastCheckMs <= 0L || nowMs < lastCheckMs || nowMs - lastCheckMs >= intervalMs

    enum class Verdict { OK, NOT_AN_APK, OTHER_APP, NOT_NEWER, OTHER_SIGNER }

    /** Whether a downloaded APK may replace the running app. */
    fun judge(
        installedPackage: String,
        installedVersionCode: Long,
        candidatePackage: String?,
        candidateVersionCode: Long,
        signersMatch: Boolean,
    ): Verdict = when {
        candidatePackage.isNullOrEmpty() -> Verdict.NOT_AN_APK
        candidatePackage != installedPackage -> Verdict.OTHER_APP
        candidateVersionCode <= installedVersionCode -> Verdict.NOT_NEWER
        !signersMatch -> Verdict.OTHER_SIGNER
        else -> Verdict.OK
    }

    /**
     * Whether the APK is signed by the installed app's key. Each set holds certificate fingerprints.
     * With one signer, a rotated key is accepted when its lineage ([candidateLineage]) includes the
     * installed key, as Android itself allows; with several signers, the sets must be equal.
     */
    fun signersMatch(installed: Set<String>, candidateSigners: Set<String>, candidateLineage: Set<String>): Boolean {
        if (installed.isEmpty() || candidateSigners.isEmpty()) return false
        if (installed.size > 1 || candidateSigners.size > 1) return installed == candidateSigners
        return installed == candidateSigners || candidateLineage.containsAll(installed)
    }
}
