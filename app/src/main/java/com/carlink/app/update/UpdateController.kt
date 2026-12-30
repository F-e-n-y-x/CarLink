package com.carlink.app.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** Where the updater is; the update dialog and About's update row are drawn from it. */
sealed interface UpdateState {
    data object Idle : UpdateState
    /** A check the driver asked for (automatic checks run silently). */
    data object Checking : UpdateState
    /** The answer to a check the driver asked for. */
    data object UpToDate : UpdateState
    data class CheckFailed(val rateLimited: Boolean) : UpdateState

    data class Available(val release: ReleaseInfo) : UpdateState
    data class Downloading(val release: ReleaseInfo, val bytes: Long, val total: Long?) : UpdateState
    data class Verifying(val release: ReleaseInfo) : UpdateState
    /** Android must allow CarLink to install apps first ("Install unknown apps"). */
    data class NeedsPermission(val release: ReleaseInfo) : UpdateState
    data class Installing(val release: ReleaseInfo) : UpdateState
    data class Failed(val release: ReleaseInfo, val error: UpdateError, val detail: String? = null) : UpdateState
}

/** The update dialog is open in these states. */
val UpdateState.showsDialog: Boolean
    get() = this is UpdateState.Available || this is UpdateState.Downloading || this is UpdateState.Verifying ||
        this is UpdateState.NeedsPermission || this is UpdateState.Installing || this is UpdateState.Failed

/**
 * Why an update did not install. The downloaded file is deleted in every case but [keepsApk]: an
 * install that did not finish leaves the checked APK for [UpdateController.installManually].
 */
enum class UpdateError(val canRetry: Boolean) {
    DOWNLOAD(true),
    CHECKSUM_MISSING(true),
    CHECKSUM_MISMATCH(false),
    UNREADABLE(false),
    WRONG_PACKAGE(false),
    NOT_NEWER(false),
    WRONG_SIGNER(false),
    INSTALL(true),
    INSTALL_CANCELLED(true),
    ;

    val keepsApk: Boolean get() = this == INSTALL || this == INSTALL_CANCELLED
}

/** The dialog offers "Install manually" (the checked APK is kept in these states). */
val UpdateState.offersManualInstall: Boolean
    get() = this is UpdateState.Installing || (this is UpdateState.Failed && error.keepsApk)

private fun VerifyFailure.toError(): UpdateError = when (this) {
    VerifyFailure.CHECKSUM_MISMATCH -> UpdateError.CHECKSUM_MISMATCH
    VerifyFailure.UNREADABLE -> UpdateError.UNREADABLE
    VerifyFailure.WRONG_PACKAGE -> UpdateError.WRONG_PACKAGE
    VerifyFailure.NOT_NEWER -> UpdateError.NOT_NEWER
    VerifyFailure.WRONG_SIGNER -> UpdateError.WRONG_SIGNER
}

/**
 * The updater: check GitHub, offer a newer release, download it into [downloadDir], verify it
 * ([UpdateVerifier]) and hand it to [installer]. UI-free; call it on the main thread. Every
 * dependency is an interface, so a launcher can reuse it and tests can drive it.
 *
 * Automatic checks ([maybeAutoCheck]) run at most every 6 hours, only when [supported] (the
 * official release build), only with "Automatically check for updates" on, and only while no
 * projection session runs (the caller passes [UpdatePolicy.sessionQuiet]). "Ignore this
 * version" silences that tag for good; "Later" closes the dialog until the next check.
 */
class UpdateController(
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val source: ReleaseSource,
    private val http: UpdateHttp,
    private val verifier: UpdateVerifier,
    private val installer: UpdateInstaller,
    private val prefs: UpdatePrefs,
    val current: AppVersion,
    /** Release build signed with the release key: the only build that checks and installs. */
    val supported: Boolean,
    private val downloadDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    /**
     * Suspends until no CarPlay or Android Auto session runs: Android's install screen must never
     * cover a projection while driving, and installing ends both engines (lifecycle audit #7).
     */
    private val awaitSessionQuiet: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _autoCheck = MutableStateFlow(prefs.autoCheckUpdates)
    /** "Automatically check for updates". */
    val autoCheck: StateFlow<Boolean> = _autoCheck.asStateFlow()

    private val _lastCheck = MutableStateFlow(prefs.lastUpdateCheckMillis)
    /** Wall-clock time of the last check, 0 for never. */
    val lastCheck: StateFlow<Long> = _lastCheck.asStateFlow()

    private val _newer = MutableStateFlow<ReleaseInfo?>(null)
    /** The newest release a check found above [current], even one the driver chose Later or Ignore for (the report sheet names it). */
    val newer: StateFlow<ReleaseInfo?> = _newer.asStateFlow()

    private var job: Job? = null
    /** [job] while it only asks GitHub; never a download or an install. */
    private var checkJob: Job? = null
    /** When the last check got no answer (0: it did), and how long automatic checks wait after it. */
    private var failedAt = 0L
    private var retryWait = 0L
    /** That check ran while Android reported no network: the next one need not wait once there is one. */
    private var failedOffline = false
    private var verifiedFile: File? = null

    init {
        // An APK left from an earlier run (the update installed, or the app was closed mid-way).
        downloadDir.listFiles()?.forEach { it.delete() }
    }

    fun setAutoCheck(enabled: Boolean) {
        prefs.autoCheckUpdates = enabled
        _autoCheck.value = enabled
    }

    private val _testVersions = MutableStateFlow(prefs.testVersions)
    /** The Beta channel: GitHub pre-releases are offered too. */
    val testVersions: StateFlow<Boolean> = _testVersions.asStateFlow()

    /**
     * About › Stable or Beta. What was found on the other channel no longer counts: an answer, a
     * known newer release (a beta must not be offered on Stable) and a check still under way. A
     * download or install the driver started goes on. The next automatic check is due at once.
     */
    fun setTestVersions(enabled: Boolean) {
        if (enabled == _testVersions.value) return
        prefs.testVersions = enabled
        _testVersions.value = enabled
        _newer.value = null
        checkJob?.cancel()
        when (_state.value) {
            UpdateState.Checking, UpdateState.UpToDate, is UpdateState.CheckFailed, is UpdateState.Available -> _state.value = UpdateState.Idle
            else -> Unit
        }
        failedAt = 0L
        failedOffline = false
        // Both ways: Stable may have a release that the offer just dropped named.
        prefs.lastUpdateCheckMillis = 0L
    }

    /**
     * Home is in front: check if one is due and [sessionQuiet]. Also continues an install that
     * waited for "Install unknown apps". Returns true when a check started.
     */
    fun maybeAutoCheck(sessionQuiet: Boolean, online: Boolean = true): Boolean {
        resumeAfterPermission()
        if (!sessionQuiet || job?.isActive == true) return false
        // An answer to About's button that came after the driver left About must not stop the checks.
        val state = _state.value
        if (state != UpdateState.Idle && state != UpdateState.UpToDate && state !is UpdateState.CheckFailed) return false
        if (!UpdatePolicy.autoCheckDue(clock(), prefs.lastUpdateCheckMillis, prefs.autoCheckUpdates, supported)) return false
        // No network reported: hardly ever worth asking, but some stereos have internet without telling Android.
        val wait = if (online) retryWait else maxOf(retryWait, UpdatePolicy.OFFLINE_RETRY_MILLIS)
        if (!(online && failedOffline) && !UpdatePolicy.retryDue(clock(), failedAt, wait)) return false
        check(manual = false, online = online)
        return true
    }

    /** About › Check for updates. Answers with [UpdateState.UpToDate], [UpdateState.CheckFailed] or the dialog. */
    fun checkNow() {
        if (!supported || job?.isActive == true) return
        if (_state.value.showsDialog) return
        check(manual = true)
    }

    private fun check(manual: Boolean, online: Boolean = true) {
        if (manual) _state.value = UpdateState.Checking
        job = scope.launch {
            val outcome = withContext(io) { source.latest() }
            log("check (${if (manual) "manual" else "automatic"}): $outcome")
            // Only an answer starts the six hours: a check before the internet was up must not.
            val now = clock()
            failedOffline = !online && outcome is CheckOutcome.Failed
            when (outcome) {
                is CheckOutcome.Newer, CheckOutcome.UpToDate -> {
                    failedAt = 0L
                    prefs.lastUpdateCheckMillis = now
                    _lastCheck.value = now
                }
                CheckOutcome.RateLimited -> { failedAt = now; retryWait = UpdatePolicy.RATE_LIMITED_RETRY_MILLIS }
                is CheckOutcome.Failed -> { failedAt = now; retryWait = UpdatePolicy.RETRY_MILLIS }
            }
            if (outcome is CheckOutcome.Newer) _newer.value = outcome.release
            _state.value = when (outcome) {
                is CheckOutcome.Newer ->
                    if (UpdatePolicy.shouldOffer(outcome.release, current, prefs.ignoredUpdateTag, manual)) UpdateState.Available(outcome.release)
                    else UpdateState.Idle
                CheckOutcome.UpToDate -> if (manual) UpdateState.UpToDate else UpdateState.Idle
                CheckOutcome.RateLimited -> if (manual) UpdateState.CheckFailed(rateLimited = true) else UpdateState.Idle
                is CheckOutcome.Failed -> if (manual) UpdateState.CheckFailed(rateLimited = false) else UpdateState.Idle
            }
        }
        checkJob = job
    }

    /**
     * The report sheet opened: find out quietly whether a newer release exists (fills [newer], never
     * opens the dialog), unless one is known already. Old versions sent reports fixed long before (#78-#80).
     */
    fun refreshNewer() {
        if (!supported || _newer.value != null || job?.isActive == true) return
        job = scope.launch {
            val outcome = withContext(io) { source.latest() }
            log("check (report): $outcome")
            if (outcome is CheckOutcome.Newer) _newer.value = outcome.release
        }
        checkJob = job
    }

    /** "Update first" on the report sheet: offer [newer] in the update dialog, even when its tag was ignored. */
    fun offerNewer() {
        val release = _newer.value ?: return
        if (job?.isActive == true || _state.value.showsDialog) return
        _state.value = UpdateState.Available(release)
    }

    /** "Later": close until the next check window. */
    fun later() {
        if (_state.value is UpdateState.Available) _state.value = UpdateState.Idle
    }

    /** "Ignore this version": never offer this tag again automatically; a newer tag is offered. */
    fun ignore() {
        val available = _state.value as? UpdateState.Available ?: return
        prefs.ignoredUpdateTag = available.release.tag
        _state.value = UpdateState.Idle
    }

    /** Close an answer or a failure. */
    fun dismiss() {
        when (_state.value) {
            UpdateState.UpToDate, is UpdateState.CheckFailed -> _state.value = UpdateState.Idle
            is UpdateState.Failed -> { deleteVerified(); _state.value = UpdateState.Idle }
            // Android's install screen is up (or never came); closing ours leaves the decision there.
            is UpdateState.Installing -> _state.value = UpdateState.Idle
            is UpdateState.Available -> later()
            else -> Unit
        }
    }

    /** "Download & install" (and "Try again" after a failure that allows it). */
    fun download() {
        val release = when (val s = _state.value) {
            is UpdateState.Available -> s.release
            is UpdateState.Failed -> s.release.takeIf { s.error.canRetry }
            else -> null
        } ?: return
        if (job?.isActive == true) return
        // Each attempt gets its own file. A cancelled attempt's thread can sit in a blocking read
        // for up to the read timeout and then deletes its file; with one shared name it deleted the
        // file of the attempt the driver started after Cancel, which then failed as unreadable.
        val file = try {
            newDownloadFile(release)
        } catch (e: IOException) {
            log("download failed: ${e.message}")
            fail(release, UpdateError.DOWNLOAD, null, e.message)
            return
        }
        _state.value = UpdateState.Downloading(release, 0L, release.apkSize.takeIf { it > 0 })
        job = scope.launch {
            try {
                val expected = release.sha256 ?: release.checksumUrl?.let { url ->
                    withContext(io) { http.getText(url) }.takeIf { it.code in 200..299 }?.body?.let(ReleaseParser::parseChecksum)
                }
                if (expected == null) {
                    fail(release, UpdateError.CHECKSUM_MISSING, file)
                    return@launch
                }
                val context = coroutineContext
                var lastPercent = -1L
                withContext(io) {
                    http.download(release.apkUrl, file, isCancelled = { !context.isActive }) { bytes, total ->
                        // A cancelled attempt still reading must not move the next attempt's bar.
                        if (!context.isActive) return@download
                        val percent = if (total != null && total > 0) bytes * 100 / total else bytes / (512 * 1024)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            _state.update { s ->
                                if (s is UpdateState.Downloading && s.release == release) s.copy(bytes = bytes, total = total ?: s.total) else s
                            }
                        }
                    }
                }
                _state.value = UpdateState.Verifying(release)
                val failure = withContext(io) { verifier.verify(file, expected) }
                if (failure != null) {
                    log("verification failed: $failure")
                    fail(release, failure.toError(), file)
                    return@launch
                }
                verifiedFile = file
                installOrAsk(release, file)
            } catch (cancelled: CancellationException) {
                file.delete()
                log("download cancelled")
                throw cancelled
            } catch (_: DownloadCancelledException) {
                file.delete()
                log("download cancelled")
            } catch (e: IOException) {
                // A cancelled attempt blocked in a read (download or checksum) ends with the read
                // timeout, not DownloadCancelledException. It must not fail the attempt the driver
                // started after Cancel, nor delete that attempt's verified file.
                if (!isActive) {
                    file.delete()
                    log("download cancelled")
                    return@launch
                }
                log("download failed: ${e.message}")
                fail(release, UpdateError.DOWNLOAD, file, e.message)
            }
        }
    }

    /** A new, unique file in [downloadDir] for one download attempt (named after the release, ending in .apk). */
    private fun newDownloadFile(release: ReleaseInfo): File {
        downloadDir.mkdirs()
        val prefix = ReleaseRepo.apkName(release.version).removeSuffix(".apk") + "-"
        return File.createTempFile(prefix, ".apk", downloadDir)
    }

    /** Cancel a download, an install waiting for the session to end, or a pending permission; the offer stays open. */
    fun cancel() {
        val release = when (val s = _state.value) {
            is UpdateState.Downloading -> s.release
            is UpdateState.Verifying -> s.release
            is UpdateState.NeedsPermission -> s.release
            else -> return
        }
        job?.cancel()
        verifiedFile?.delete()
        verifiedFile = null
        _state.value = UpdateState.Available(release)
    }

    /** Opens Android's "Install unknown apps" page; the install continues when Home resumes. */
    fun openInstallPermission() = installer.openInstallPermissionSettings()

    /**
     * "Install manually": opens the kept, checked APK in Android's own installer screen. Some head
     * units block PackageInstaller sessions silently, so the automatic install never shows a screen.
     */
    fun installManually() {
        val release = when (val s = _state.value) {
            is UpdateState.Installing -> s.release
            is UpdateState.Failed -> s.release.takeIf { s.error.keepsApk }
            else -> null
        } ?: return
        val file = verifiedFile?.takeIf { it.isFile } ?: return
        if (installer.openForManualInstall(file)) {
            log("manual install: opened ${file.name}")
        } else {
            log("manual install: no app opened ${file.name}")
            fail(release, UpdateError.INSTALL, null, "no app opened the file")
        }
    }

    private fun resumeAfterPermission() {
        val waiting = _state.value as? UpdateState.NeedsPermission ?: return
        val file = verifiedFile ?: return
        if (!installer.canInstall()) return
        // Home resumes often: an install already waiting (for the session to end) is the only one.
        // A second job would install twice, or fail visibly after Cancel had deleted the file.
        if (job?.isActive == true) return
        job = scope.launch { installOrAsk(waiting.release, file) }
    }

    private suspend fun installOrAsk(release: ReleaseInfo, file: File) {
        if (!installer.canInstall()) {
            _state.value = UpdateState.NeedsPermission(release)
            return
        }
        awaitSessionQuiet()
        _state.value = UpdateState.Installing(release)
        try {
            // The file stays until Android answers: when its install screen never comes, it is what
            // "Install manually" opens.
            withContext(io) { installer.install(file) }
        } catch (e: IOException) {
            log("install failed: ${e.message}")
            fail(release, UpdateError.INSTALL, null, e.message)
        }
    }

    /** The PackageInstaller session's answer (UpdateInstallReceiver). */
    fun onInstallStatus(status: InstallStatus) {
        val installing = _state.value as? UpdateState.Installing ?: run {
            // The dialog was closed while Android's install screen was up: only tidy up.
            if (status !is InstallStatus.WaitingForUser) deleteVerified()
            return
        }
        log("install: $status")
        when (status) {
            InstallStatus.WaitingForUser -> Unit
            // Usually not seen: Android stops CarLink to replace it.
            InstallStatus.Success -> { deleteVerified(); _state.value = UpdateState.Idle }
            InstallStatus.Aborted -> fail(installing.release, UpdateError.INSTALL_CANCELLED, null)
            is InstallStatus.Failure -> fail(installing.release, UpdateError.INSTALL, null, status.message)
        }
    }

    private fun fail(release: ReleaseInfo, error: UpdateError, file: File?, detail: String? = null) {
        file?.delete()
        if (!error.keepsApk) deleteVerified()
        _state.value = UpdateState.Failed(release, error, detail)
    }

    private fun deleteVerified() {
        verifiedFile?.delete()
        verifiedFile = null
    }
}
