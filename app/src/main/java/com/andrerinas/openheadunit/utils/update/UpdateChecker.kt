package com.andrerinas.openheadunit.utils.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.report.InternetCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException

/**
 * In-app updates from BLYD's GitHub releases: check, download (download page first, then the
 * release asset), verify (SHA256SUMS.txt, package, versionCode, signing key) and hand the APK to
 * Android's installer. The car's browser struggles with GitHub's redirects, so the app does it.
 *
 * Everything runs on its own background scope, so leaving the About screen does not stop a
 * download. The UI observes [state] and calls [action] to know what its button does.
 */
object UpdateChecker {
    const val RELEASES_URL = "https://api.github.com/repos/Ausama0/BLYD/releases?per_page=10"
    /** Serves the newest APK directly, without GitHub's redirects. */
    const val PAGES_APK_URL = "https://ausama0.github.io/BLYD/BLYD.apk"
    const val DOWNLOAD_PAGE_URL = "https://ausama0.github.io/BLYD/"

    private const val PREFS = "blyd_updates"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val UPDATE_DIR = "updates"
    private const val MAX_LIST_BYTES = 2 * 1024 * 1024
    private const val MAX_SUMS_BYTES = 64 * 1024
    private const val MAX_APK_BYTES = 200L * 1024L * 1024L
    private const val SPACE_MARGIN_BYTES = 10L * 1024L * 1024L

    /** What the update button does in the current state. */
    enum class Action { CHECK, DOWNLOAD, INSTALL, OPEN_DOWNLOAD_PAGE, CANCEL, NONE }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var job: Job? = null
    /** Bumped by every new task and by [cancel]: a task only publishes while it is current. */
    private var generation = 0
    private var release: Release? = null
    private var verifiedApk: File? = null
    /** The running check is an automatic one: its failures are only logged. */
    private var quietCheck = false

    /** False in a test build and before Android 5.0: those are pointed to the download page. */
    fun canInstallItself(context: Context): Boolean =
        UpdatePolicy.canInstallItself(context.packageName, BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT)

    fun isTestBuild(context: Context): Boolean =
        UpdatePolicy.isTestBuild(context.packageName, BuildConfig.VERSION_NAME)

    /** Android 8.0+: BLYD has not been allowed to install apps yet. Ask before installing. */
    fun needsInstallPermission(context: Context): Boolean = UpdateInstaller.needsInstallPermission(context)

    /** The "Install unknown apps" screen for BLYD, or null before Android 8.0. */
    fun installPermissionIntent(context: Context): Intent? = UpdateInstaller.installPermissionIntent(context)

    /** Checks now, because the driver asked. The answer, good or bad, is published to [state]. */
    fun check(context: Context) {
        startCheck(context.applicationContext, quiet = false)
    }

    /**
     * Checks in the background if the last check was 12 hours ago or more and the car has a
     * network. Failures are only logged (the state goes back to what it was), so a banner only
     * changes when there is something to offer. Returns whether a check started.
     */
    fun checkIfDue(context: Context): Boolean {
        val app = context.applicationContext
        when (_state.value) {
            is UpdateState.Checking, is UpdateState.Available, is UpdateState.Downloading,
            is UpdateState.ReadyToInstall, is UpdateState.Installing -> return false
            else -> Unit
        }
        val last = prefs(app).getLong(KEY_LAST_CHECK, 0L)
        if (!UpdatePolicy.isDue(last, System.currentTimeMillis())) return false
        if (InternetCheck.state(app) == InternetCheck.State.NONE) return false
        return startCheck(app, quiet = true)
    }

    /**
     * Downloads the release the last check found, verifies it and hands it to Android's installer.
     * From Android 8.0, ask first for "Install unknown apps" ([needsInstallPermission]).
     */
    fun downloadAndInstall(context: Context) {
        val app = context.applicationContext
        if (!canInstallItself(app)) {
            UpdateLog.w("this build cannot install updates itself; the download page has them")
            return
        }
        val target = synchronized(lock) { release }
        if (target == null) {
            UpdateLog.w("nothing to download: no release has been found yet")
            return
        }
        startTask(UpdateState.Downloading(target.version, -1), UpdateFailure.DOWNLOAD_FAILED) { gen ->
            runDownload(app, gen, target)
        }
    }

    /** Hands the downloaded, verified APK to Android's installer (again, after a cancelled prompt). */
    fun install(context: Context) {
        val app = context.applicationContext
        val (target, apk) = synchronized(lock) { release to verifiedApk }
        if (target == null || apk == null || !apk.exists()) {
            UpdateLog.w("nothing to install: the download is missing")
            return
        }
        startTask(null, UpdateFailure.INSTALL_FAILED) { gen -> runInstall(app, gen, target.version, apk) }
    }

    /** Stops a check or download. A stopped download goes back to "available". */
    fun cancel() {
        synchronized(lock) {
            val current = _state.value
            if (current !is UpdateState.Downloading && current !is UpdateState.Checking) return
            generation++
            job?.cancel()
            job = null
            quietCheck = false
            val target = release
            _state.value = if (current is UpdateState.Downloading && target != null) {
                UpdateState.Available(target.version, target.notes, true)
            } else {
                UpdateState.Idle
            }
        }
        UpdateLog.i("stopped by the driver")
    }

    fun action(): Action = synchronized(lock) {
        when (val s = _state.value) {
            is UpdateState.Idle, is UpdateState.UpToDate -> Action.CHECK
            is UpdateState.Checking -> Action.NONE
            is UpdateState.Available -> if (s.canInstall) Action.DOWNLOAD else Action.OPEN_DOWNLOAD_PAGE
            is UpdateState.Downloading -> Action.CANCEL
            // Installing stays tappable: if Android's confirmation never showed, the driver can retry.
            is UpdateState.ReadyToInstall, is UpdateState.Installing -> Action.INSTALL
            is UpdateState.Failed -> when (s.reason.retry) {
                UpdateFailure.Step.CHECK -> Action.CHECK
                UpdateFailure.Step.DOWNLOAD -> if (release != null) Action.DOWNLOAD else Action.CHECK
                UpdateFailure.Step.INSTALL -> when {
                    verifiedApk?.exists() == true -> Action.INSTALL
                    release != null -> Action.DOWNLOAD
                    else -> Action.CHECK
                }
            }
        }
    }

    // --- Answers from Android's installer (UpdateInstallReceiver) ---

    internal fun onConfirmationShown() {
        UpdateLog.i("Android is asking the driver to confirm the update")
    }

    internal fun onInstallResult(app: Context, status: Int, message: String?) {
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                // Usually heard by the new version, started fresh after the old one was replaced.
                UpdateLog.i("Android installed the update; running ${BuildConfig.VERSION_NAME}")
                synchronized(lock) {
                    generation++
                    release = null
                    verifiedApk = null
                    _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                }
                clearDir(updateDir(app))
                Toast.makeText(app, app.getString(R.string.update_installed, BuildConfig.VERSION_NAME), Toast.LENGTH_LONG).show()
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                UpdateLog.i("the update was not confirmed")
                synchronized(lock) {
                    val target = release
                    _state.value = if (target != null && verifiedApk?.exists() == true) {
                        UpdateState.ReadyToInstall(target.version)
                    } else {
                        UpdateState.Idle
                    }
                }
            }
            else -> {
                val name = statusName(status)
                UpdateLog.w("Android did not install the update: $name ${message.orEmpty()}")
                val detail = message?.trim()?.take(160)?.takeIf { it.isNotEmpty() } ?: name
                synchronized(lock) { _state.value = UpdateState.Failed(UpdateFailure.INSTALL_FAILED, detail) }
            }
        }
    }

    // --- The work ---

    private fun startCheck(app: Context, quiet: Boolean): Boolean {
        synchronized(lock) {
            if (job?.isActive == true) {
                // The driver asked while an automatic check runs: show that one and its answer.
                if (!quiet && quietCheck) {
                    quietCheck = false
                    _state.value = UpdateState.Checking
                    return true
                }
                return false
            }
            quietCheck = quiet
        }
        val before = _state.value
        val shown = if (quiet) null else UpdateState.Checking
        return startTask(shown, UpdateFailure.BAD_ANSWER) { gen -> runCheck(app, gen, before) }
    }

    /**
     * Starts [block] unless a task is running. [shown] (if not null) is published first. When
     * [block] throws unexpectedly, the state becomes [onError].
     */
    private fun startTask(
        shown: UpdateState?,
        onError: UpdateFailure,
        block: suspend (Int) -> Unit,
    ): Boolean {
        synchronized(lock) {
            if (job?.isActive == true) return false
            val gen = ++generation
            if (shown != null) _state.value = shown
            job = scope.launch {
                try {
                    block(gen)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    UpdateLog.w("stopped unexpectedly: ${UpdateLog.describe(e)}")
                    publish(gen, UpdateState.Failed(onError, e.javaClass.simpleName))
                }
            }
            return true
        }
    }

    private fun publish(gen: Int, next: UpdateState): Boolean {
        synchronized(lock) {
            if (gen != generation) return false
            _state.value = next
            return true
        }
    }

    private fun runCheck(app: Context, gen: Int, before: UpdateState) {
        try {
            checkNow(app, gen, before)
        } catch (e: Exception) {
            UpdateLog.w("the check stopped unexpectedly: ${UpdateLog.describe(e)}")
            failCheck(gen, before, UpdateFailure.BAD_ANSWER, e.javaClass.simpleName)
        } finally {
            // quietCheck means "an automatic check is running"; it no longer is.
            synchronized(lock) { if (gen == generation) quietCheck = false }
        }
    }

    /** An automatic check only logs its failure and goes back to [before]; one the driver asked for shows it. */
    private fun failCheck(gen: Int, before: UpdateState, reason: UpdateFailure, detail: String? = null) {
        synchronized(lock) {
            if (gen != generation) return
            _state.value = if (quietCheck) before else UpdateState.Failed(reason, detail)
        }
    }

    private fun checkNow(app: Context, gen: Int, before: UpdateState) {
        fun fail(reason: UpdateFailure, detail: String? = null) = failCheck(gen, before, reason, detail)
        val quiet = synchronized(lock) { quietCheck }
        if (InternetCheck.state(app) == InternetCheck.State.NONE) {
            UpdateLog.i("the car has no internet connection; not checking")
            fail(UpdateFailure.NO_INTERNET)
            return
        }
        prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
        forgetDownload(app, gen)
        val installed = BuildConfig.VERSION_NAME
        UpdateLog.i("checking GitHub for a release newer than $installed" + if (quiet) " (automatic)" else "")
        val answer = try {
            UpdateHttp.get(RELEASES_URL, apiHeaders(), MAX_LIST_BYTES)
        } catch (e: UpdateHttp.TooLargeException) {
            UpdateLog.w("the release list was too large")
            fail(UpdateFailure.BAD_ANSWER, "too large")
            return
        } catch (e: IOException) {
            UpdateLog.w("could not reach GitHub: ${UpdateLog.describe(e)}")
            fail(UpdateFailure.UNREACHABLE)
            return
        }
        val status = answer.status
        if (status == 429 || (status == 403 && answer.header("x-ratelimit-remaining") == "0")) {
            UpdateLog.w("GitHub's request limit is reached (HTTP $status)")
            fail(UpdateFailure.RATE_LIMITED)
            return
        }
        if (status !in 200..299) {
            UpdateLog.w("GitHub answered HTTP $status")
            fail(UpdateFailure.BAD_ANSWER, "HTTP $status")
            return
        }
        val picked = try {
            ReleaseFeed.pick(answer.body)
        } catch (e: JSONException) {
            UpdateLog.w("could not read GitHub's release list")
            fail(UpdateFailure.BAD_ANSWER, "unreadable")
            return
        }
        if (picked == null) {
            UpdateLog.i("no release has both its APK and ${ReleaseFeed.SUMS_NAME}; nothing to offer")
            upToDate(gen, installed)
            return
        }
        if (!AppVersion.isNewer(picked.tag, installed)) {
            UpdateLog.i("newest release is ${picked.tag}; $installed is up to date")
            upToDate(gen, installed)
            return
        }
        val canInstall = canInstallItself(app)
        UpdateLog.i(
            "BLYD ${picked.version} is available (installed $installed" +
                (if (picked.prerelease) ", pre-release" else "") +
                (if (canInstall) ")" else "; this build is pointed to the download page)")
        )
        synchronized(lock) {
            if (gen != generation) return
            release = picked
            _state.value = UpdateState.Available(picked.version, picked.notes, canInstall)
        }
    }

    private suspend fun runDownload(app: Context, gen: Int, target: Release) {
        val coroutine = currentCoroutineContext()
        val dir = updateDir(app)
        clearDir(dir)

        // The checksum list first: without the APK's line nothing gets installed.
        val sums = try {
            UpdateHttp.get(target.sumsUrl, fileHeaders(), MAX_SUMS_BYTES)
        } catch (e: IOException) {
            UpdateLog.w("could not download ${ReleaseFeed.SUMS_NAME}: ${UpdateLog.describe(e)}")
            publish(gen, UpdateState.Failed(UpdateFailure.DOWNLOAD_FAILED, shortReason(e)))
            return
        }
        if (sums.status !in 200..299) {
            UpdateLog.w("${ReleaseFeed.SUMS_NAME} answered HTTP ${sums.status}")
            publish(gen, UpdateState.Failed(UpdateFailure.DOWNLOAD_FAILED, "HTTP ${sums.status}"))
            return
        }
        val expected = Sha256Sums.find(sums.body, target.apkName)
        if (expected == null) {
            UpdateLog.w("${ReleaseFeed.SUMS_NAME} does not list ${target.apkName}")
            publish(gen, UpdateState.Failed(UpdateFailure.NO_CHECKSUM))
            return
        }
        if (target.apkSize > 0) {
            val free = dir.usableSpace
            if (free > 0 && free < target.apkSize + SPACE_MARGIN_BYTES) {
                UpdateLog.w("not enough free space: ${free / 1024 / 1024} MB free, ${target.apkSize / 1024 / 1024} MB needed")
                publish(gen, UpdateState.Failed(UpdateFailure.NO_SPACE))
                return
            }
        }

        // The download page first (no redirects), then the release asset. The page serves whatever
        // is newest and is cached for a few minutes, so a mismatch there falls through to the asset.
        val part = File(dir, "${target.apkName}.$gen.part")
        var failure = UpdateState.Failed(UpdateFailure.DOWNLOAD_FAILED)
        var downloaded = false
        for ((source, url) in listOf("download page" to PAGES_APK_URL, "release asset" to target.apkUrl)) {
            if (!coroutine.isActive) return
            publish(gen, UpdateState.Downloading(target.version, -1))
            part.delete()
            val digest = try {
                UpdateHttp.download(
                    url, fileHeaders(), part, target.apkSize, MAX_APK_BYTES,
                    onProgress = { percent -> publish(gen, UpdateState.Downloading(target.version, percent)) },
                    cancelled = { !coroutine.isActive },
                )
            } catch (e: CancellationException) {
                part.delete()
                throw e
            } catch (e: IOException) {
                part.delete()
                UpdateLog.w("downloading from the $source failed: ${UpdateLog.describe(e)}")
                val reason = if (isOutOfSpace(e)) UpdateFailure.NO_SPACE else UpdateFailure.DOWNLOAD_FAILED
                failure = UpdateState.Failed(reason, shortReason(e))
                continue
            }
            if (!Sha256Sums.same(digest, expected)) {
                part.delete()
                UpdateLog.w("the file from the $source does not match ${ReleaseFeed.SUMS_NAME}; deleted it")
                failure = UpdateState.Failed(UpdateFailure.CHECKSUM_MISMATCH)
                continue
            }
            UpdateLog.i("downloaded ${target.apkName} from the $source (${part.length()} bytes); its SHA-256 matches")
            downloaded = true
            break
        }
        if (!downloaded) {
            publish(gen, failure)
            return
        }
        if (!isCurrent(gen)) {
            part.delete()
            return
        }
        val apk = File(dir, target.apkName)
        apk.delete()
        if (!part.renameTo(apk)) {
            part.delete()
            UpdateLog.w("could not move the download into place")
            publish(gen, UpdateState.Failed(UpdateFailure.DOWNLOAD_FAILED, "storage"))
            return
        }

        val verdict = ApkInspector.inspect(app, apk)
        if (verdict != UpdatePolicy.Verdict.OK) {
            apk.delete()
            publish(gen, UpdateState.Failed(failureFor(verdict)))
            return
        }
        val ready = synchronized(lock) {
            if (gen != generation) {
                false
            } else {
                verifiedApk = apk
                _state.value = UpdateState.ReadyToInstall(target.version)
                true
            }
        }
        if (!ready) return
        // The About screen asks for "Install unknown apps" before downloading. If the driver chose
        // "Try anyway" without it, Android's installer shows its own prompt with a Settings link.
        if (UpdateInstaller.needsInstallPermission(app)) {
            UpdateLog.i("BLYD is not yet allowed to install apps; Android's installer will ask")
        }
        runInstall(app, gen, target.version, apk)
    }

    private fun runInstall(app: Context, gen: Int, version: String, apk: File) {
        if (Build.VERSION.SDK_INT < 21) {
            publish(gen, UpdateState.Failed(UpdateFailure.INSTALL_FAILED, "Android ${Build.VERSION.RELEASE}"))
            return
        }
        if (!apk.exists()) {
            synchronized(lock) { verifiedApk = null }
            UpdateLog.w("the downloaded file is gone")
            publish(gen, UpdateState.Failed(UpdateFailure.DOWNLOAD_FAILED, "file missing"))
            return
        }
        publish(gen, UpdateState.Installing(version))
        try {
            val session = UpdateInstaller.commit(app, apk)
            UpdateLog.i("handed BLYD $version to Android's installer (session $session)")
        } catch (e: Exception) {
            UpdateLog.w("Android's installer refused the file: ${UpdateLog.describe(e)}")
            publish(gen, UpdateState.Failed(UpdateFailure.INSTALL_FAILED, e.javaClass.simpleName))
        }
    }

    // --- Helpers ---

    private fun isCurrent(gen: Int): Boolean = synchronized(lock) { gen == generation }

    private fun upToDate(gen: Int, installed: String) {
        synchronized(lock) {
            if (gen != generation) return
            release = null
            _state.value = UpdateState.UpToDate(installed)
        }
    }

    /** A new check forgets an earlier download, unless another task took over meanwhile. */
    private fun forgetDownload(app: Context, gen: Int) {
        val forget = synchronized(lock) {
            if (gen != generation) {
                false
            } else {
                verifiedApk = null
                true
            }
        }
        if (forget) clearDir(updateDir(app))
    }

    private fun failureFor(verdict: UpdatePolicy.Verdict): UpdateFailure = when (verdict) {
        UpdatePolicy.Verdict.OK, UpdatePolicy.Verdict.NOT_AN_APK -> UpdateFailure.NOT_AN_APK
        UpdatePolicy.Verdict.OTHER_APP -> UpdateFailure.OTHER_APP
        UpdatePolicy.Verdict.NOT_NEWER -> UpdateFailure.NOT_NEWER
        UpdatePolicy.Verdict.OTHER_SIGNER -> UpdateFailure.OTHER_SIGNER
    }

    private fun shortReason(e: IOException): String = when (e) {
        is UpdateHttp.StatusException -> "HTTP ${e.status}"
        is UpdateHttp.TooLargeException -> "too large"
        is SocketTimeoutException -> "timed out"
        is UnknownHostException -> "no connection"
        else -> e.javaClass.simpleName
    }

    private fun isOutOfSpace(e: IOException): Boolean {
        val message = e.message ?: return false
        return message.contains("ENOSPC") || message.contains("No space", ignoreCase = true)
    }

    private fun statusName(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE -> "failure"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "blocked"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "aborted"
        PackageInstaller.STATUS_FAILURE_INVALID -> "invalid"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "conflict"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "storage"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "incompatible"
        else -> "status $status"
    }

    private fun userAgent() = "BLYD/" + BuildConfig.VERSION_NAME

    private fun apiHeaders() = mapOf(
        "Accept" to "application/vnd.github+json",
        "X-GitHub-Api-Version" to "2022-11-28",
        "User-Agent" to userAgent(),
    )

    private fun fileHeaders() = mapOf(
        "Accept" to "*/*",
        // Plain bytes: a compressed answer would hide the length the progress is computed from.
        "Accept-Encoding" to "identity",
        "Cache-Control" to "no-cache",
        "User-Agent" to userAgent(),
    )

    private fun prefs(app: Context): SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun updateDir(app: Context): File {
        val dir = File(app.cacheDir, UPDATE_DIR)
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    private fun clearDir(dir: File) {
        dir.listFiles()?.forEach { it.delete() }
    }
}
