package com.andrerinas.openheadunit.utils.update

/** Where an in-app update stands. Published by [UpdateChecker.state]. */
sealed class UpdateState {
    /** Nothing checked yet in this run of the app (or an automatic check found nothing to say). */
    object Idle : UpdateState() { override fun toString() = "Idle" }

    object Checking : UpdateState() { override fun toString() = "Checking" }

    /** No release newer than [installedVersion] (the running versionName). */
    data class UpToDate(val installedVersion: String) : UpdateState()

    /**
     * BLYD [version] (e.g. "1.0.4") can be installed. [notes] is a short plain-text summary of the
     * release notes, possibly empty. [canInstall] is false in a test build (and before Android 5.0):
     * the update is then only offered on the download page.
     */
    data class Available(val version: String, val notes: String, val canInstall: Boolean) : UpdateState()

    /** [progress] is 0–100, or -1 while the size is unknown. */
    data class Downloading(val version: String, val progress: Int) : UpdateState()

    /** Downloaded and verified (checksum, package, version and signature); waiting to be installed. */
    data class ReadyToInstall(val version: String) : UpdateState()

    /** Handed to Android's installer; Android shows its own confirmation. */
    data class Installing(val version: String) : UpdateState()

    /** [detail] is a short technical note (an HTTP status, the installer's message), or null. */
    data class Failed(val reason: UpdateFailure, val detail: String? = null) : UpdateState()
}

/** Why an update stopped, and which step "Try again" repeats. */
enum class UpdateFailure(val retry: Step) {
    NO_INTERNET(Step.CHECK),
    UNREACHABLE(Step.CHECK),
    RATE_LIMITED(Step.CHECK),
    /** GitHub answered something unexpected; the detail says what. */
    BAD_ANSWER(Step.CHECK),
    DOWNLOAD_FAILED(Step.DOWNLOAD),
    /** SHA256SUMS.txt does not list the APK. */
    NO_CHECKSUM(Step.CHECK),
    CHECKSUM_MISMATCH(Step.DOWNLOAD),
    NO_SPACE(Step.DOWNLOAD),
    NOT_AN_APK(Step.CHECK),
    /** The APK is another package. */
    OTHER_APP(Step.CHECK),
    /** The APK's versionCode is not higher than the installed one. */
    NOT_NEWER(Step.CHECK),
    /** The APK is not signed with the installed app's key. */
    OTHER_SIGNER(Step.CHECK),
    INSTALL_FAILED(Step.INSTALL);

    enum class Step { CHECK, DOWNLOAD, INSTALL }
}
