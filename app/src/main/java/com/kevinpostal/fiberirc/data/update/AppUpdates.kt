package com.kevinpostal.fiberirc.data.update

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.os.Build
import com.google.android.gms.tasks.Task
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.kevinpostal.fiberirc.BuildConfig
import com.kevinpostal.fiberirc.data.diagnostics.AppLog
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Where this installation receives updates, from the installer that installed it. */
enum class UpdateChannel { PLAY, APK }

/** How a known newer release is installed. Only validated destinations are ever constructed. */
sealed interface UpdateDestination {
    /**
     * Google Play. [flexibleAllowed] is Play's FLEXIBLE eligibility at check time: true → in-app flow (which must
     * re-fetch fresh `AppUpdateInfo` before starting), false → external Play listing handoff.
     */
    data class Play(val flexibleAllowed: Boolean) : UpdateDestination

    /**
     * The pinned, versioned APK asset URL that [ApkReleaseClient] validated, never "latest". With [file] the app can
     * download and check it itself; without, the URL is only ever opened externally.
     */
    data class Apk(val url: String, val file: ApkFile? = null) : UpdateDestination
}

/**
 * A newer release for this installation's channel. Play reports only the build number, so [versionName] is null
 * for Play: show "build [versionCode]" rather than inventing a marketing version.
 */
data class AvailableRelease(
    val versionCode: Int,
    val versionName: String?,
    val destination: UpdateDestination,
) {
    val channel: UpdateChannel
        get() = when (destination) {
            is UpdateDestination.Play -> UpdateChannel.PLAY
            is UpdateDestination.Apk -> UpdateChannel.APK
        }

    /** `play:<versionCode>` / `apk:<versionCode>`: the per-channel identity suppression is keyed on. */
    val id: String get() = "${if (channel == UpdateChannel.PLAY) "play" else "apk"}:$versionCode"
}

/** What is known about updates. Presentation is separate: see [UpdateNotice]. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AvailableRelease) : UpdateState

    /** A newer APK exists but needs Android API [minSdk] (only the APK channel reports minimum SDK). */
    data class RequiresOs(val versionCode: Int, val versionName: String, val minSdk: Int) : UpdateState

    /** The channel couldn't answer: unresolved installer, store/network error, malformed metadata or timeout. */
    data object Unavailable : UpdateState

    /**
     * A Play flexible download or the app's own APK download; [progress] is null until the total size is known.
     * [quiet] is an APK download nobody asked for: only the Settings row shows it.
     */
    data class Downloading(
        val release: AvailableRelease,
        val bytesDownloaded: Long,
        val totalBytesToDownload: Long,
        val quiet: Boolean = false,
    ) : UpdateState {
        val progress: Float?
            get() = if (totalBytesToDownload > 0) {
                (bytesDownloaded.toFloat() / totalBytesToDownload).coerceIn(0f, 1f)
            } else {
                null
            }
    }

    /**
     * The download finished. A Play update completes only on an explicit restart; a verified APK also installs by
     * itself while the app isn't in use, where Android and the person allow that.
     */
    data class Downloaded(val release: AvailableRelease) : UpdateState
    data class Installing(val release: AvailableRelease) : UpdateState
}

enum class UpdateProblem { OPEN, INSTALL }

/** What installing an update right now would cut off, the gravest first. */
enum class UpdateBlocker { CALL, DRAFT, UPLOAD }

/**
 * How the notice offers an available APK release: handed to the browser (today's way, and the only one for a release
 * the app can't install itself), downloaded by the app, or the one-time permission first.
 */
enum class ApkOffer { BROWSER, DOWNLOAD, ALLOW }

/**
 * Something to present, separate from [AppUpdates.state] so dismissing it never discards an available or
 * downloaded update. [sequence] increases for every notice, so an identical manual recheck still produces a new
 * value. [manual] notices answer a Settings check (any outcome, suppression ignored); automatic ones only ever
 * carry [UpdateState.Available] or [UpdateState.Downloaded] and must wait for a safe foreground presentation.
 * [blocker] answers "Restart to update" with what has to be finished first; the update stays downloaded.
 */
data class UpdateNotice(
    val sequence: Long,
    val manual: Boolean,
    val outcome: UpdateState,
    val problem: UpdateProblem? = null,
    val blocker: UpdateBlocker? = null,
)

/** The parts of Play's `AppUpdateInfo` the checker uses; the info itself is never retained (consent needs fresh info). */
data class PlayUpdateStatus(
    val updateAvailability: Int,
    val availableVersionCode: Int,
    val installStatus: Int,
    val flexibleAllowed: Boolean,
    val bytesDownloaded: Long,
    val totalBytesToDownload: Long,
)

fun AppUpdateInfo.toPlayUpdateStatus() = PlayUpdateStatus(
    updateAvailability = updateAvailability(),
    availableVersionCode = availableVersionCode(),
    installStatus = installStatus(),
    flexibleAllowed = isUpdateTypeAllowed(AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build()),
    bytesDownloaded = bytesDownloaded(),
    totalBytesToDownload = totalBytesToDownload(),
)

/**
 * Optional app updates for this installation's channel (one per process, `Deps.appUpdates`). Play installs ask Play,
 * which is authoritative: its errors are unavailable and never fall back to APKs. Other installs read the pinned
 * GitHub APK releases through a plain, unauthenticated [ApkReleaseClient].
 *
 * Automatic checks run on foreground at most once per 24 hours (the attempt is recorded before any query; a clock
 * moving backwards permits one new attempt) and never in DEBUG builds. Manual checks bypass the interval and notice
 * suppression. Concurrent checks share one query. Later, cancellation and external handoff suppress the same
 * release's automatic notice for 24 hours.
 *
 * With a [SelfUpdater] (every build but Play's) and "Update automatically" on, an APK installation updates itself:
 * the found release is saved, downloaded on an unmetered network, and installed while the app isn't in use. Android
 * 12 and newer do that without a tap once the person allowed IRC Fiber to install apps, which the first found update
 * asks for; older versions get "Restart to update". An explicit Update downloads on any network; an explicit
 * restart never installs over a call, unsent text or a running upload. An automatic attempt that didn't end in an
 * installed update is repeated once a day at most, and after [MAX_FAILURES] failures a release is only offered
 * through the browser. With the switch off nothing runs in the background and Update opens the browser.
 *
 * Constructing it performs no query. Main-thread confined: call everything from the main thread (Play delivers
 * install-state callbacks there).
 */
class AppUpdates internal constructor(
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val automaticChecks: Boolean,
    private val installedVersionCode: Int,
    private val sdkInt: Int,
    private val resolveChannel: () -> UpdateChannel,
    private val playManager: Lazy<AppUpdateManager>,
    private val apkLookup: suspend () -> ApkRelease,
    private val queryPlay: suspend () -> PlayUpdateStatus = {
        playManager.value.appUpdateInfo.await().toPlayUpdateStatus()
    },
    private val now: () -> Long = System::currentTimeMillis,
    private val queryTimeoutMillis: Long = QUERY_TIMEOUT_MILLIS,
    private val self: SelfUpdater? = null,
) {
    /** [blocker] names what installing now would cut off; [connected] is whether the IRC connections are running. */
    constructor(context: Context, blocker: () -> UpdateBlocker?, connected: () -> Boolean) : this(
        context.applicationContext, ApkReleaseClient.forBuild(BuildConfig.UPDATE_TEST_ORIGIN), blocker, connected,
    )

    private constructor(
        app: Context,
        apkClient: ApkReleaseClient,
        blocker: () -> UpdateBlocker?,
        connected: () -> Boolean,
    ) : this(
        prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE),
        scope = MainScope(),
        // A debug build pointed at a test origin checks like a release build, so the whole path can be exercised.
        automaticChecks = !BuildConfig.DEBUG || BuildConfig.UPDATE_TEST_ORIGIN.isNotEmpty(),
        installedVersionCode = BuildConfig.VERSION_CODE,
        sdkInt = Build.VERSION.SDK_INT,
        resolveChannel = { installChannel(app) },
        playManager = lazy { AppUpdateManagerFactory.create(app) },
        apkLookup = apkClient::latest,
        self = if (BuildConfig.SELF_UPDATE) DeviceSelfUpdater(app, apkClient.client, blocker, connected) else null,
    )

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _automatic = MutableStateFlow(prefs.getBoolean(KEY_AUTOMATIC, true))

    /** The Settings switch "Update automatically"; only an installation that [updatesItself] acts on it. */
    val automatic: StateFlow<Boolean> = _automatic.asStateFlow()

    /** An APK installation of a build that may install its own updates: Settings shows the switch. */
    val updatesItself: Boolean
        get() = self != null && runCatching { resolveChannel() == UpdateChannel.APK }.getOrDefault(false)

    private val _notice = MutableStateFlow<UpdateNotice?>(null)
    val notice: StateFlow<UpdateNotice?> = _notice.asStateFlow()

    /** True while a check query runs, even when [state] keeps showing a download in progress. */
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** The one Play manager, shared with the activity-bound Play flow (consent launcher and install listener). */
    val appUpdateManager: AppUpdateManager get() = playManager.value

    private var sequence = 0L
    private var inFlight: Flight? = null

    private class Flight(var manual: Boolean) {
        lateinit var job: Job
    }

    /** The app's own APK download, and whether the person asked for it (then it may use any network). */
    private var transfer: Job? = null
    private var transferRequested = false

    /** An automatic download the network cut off; the background job asks to be run again for it. */
    private var transferInterrupted = false

    /** The staging and commit of an install session, the committed session, and whether Android's dialog is up. */
    private var installing: Job? = null
    private var installSession: Int? = null
    private var confirming = false

    init {
        restoreFound()
    }

    /**
     * Checks the installation's channel. Automatic checks ([manual] false) are throttled and silent unless they find
     * an unsuppressed release; manual ones always produce a [notice]. Joins a check already running (upgrading it to
     * manual when needed). Cancelling the caller doesn't cancel the shared check.
     */
    suspend fun check(manual: Boolean) {
        if (!manual && !claimAutomaticAttempt()) return
        val flight = inFlight?.also { if (manual) it.manual = true } ?: launchCheck(manual)
        flight.job.join()
    }

    /**
     * One foreground query: a due availability check also restores Play install state. Between those checks,
     * probe the install state independently so an already downloaded update is never hidden by the interval.
     */
    suspend fun onForeground() {
        // Back from Android's install confirmation without an answer: the update is still only downloaded.
        val unanswered = (_state.value as? UpdateState.Installing)?.release
        if (confirming && unanswered != null) _state.value = UpdateState.Downloaded(unanswered)
        confirming = false
        if (!automaticChecks) return
        val flight = inFlight
        when {
            flight != null -> flight.job.join()
            claimAutomaticAttempt() -> launchCheck(manual = false).job.join()
            else -> restoreInstallState()
        }
        // Also the way back from "Allow": with the permission the download continues by itself.
        continueAutomatically()
    }

    /**
     * Re-reads Play's install state so a download that progressed or finished while the app was away (or before
     * the activity was recreated) is shown. Not throttled; does nothing for APK installs; failures are silent.
     */
    suspend fun restoreInstallState() {
        if (inFlight != null) return
        val channel = try {
            resolveChannel()
        } catch (e: Exception) {
            AppLog.w(TAG, "updates: install channel unavailable", e)
            return
        }
        if (channel != UpdateChannel.PLAY) return
        val status = bounded("Play install state") { queryPlay() } ?: return
        if (inFlight != null) return // a check started meanwhile and owns the outcome
        val outcome = playOutcome(status)
        val current = _state.value
        when {
            outcome.inProgress -> {
                _state.value = outcome
                if (outcome is UpdateState.Downloaded && !isSuppressed(outcome.release.id)) {
                    automaticNotice(outcome)
                }
            }
            // The download ended elsewhere (cancelled from the notification, failed): show what Play reports now.
            current.inProgress -> _state.value = outcome
            else -> Unit // availability changes wait for the throttled automatic check
        }
    }

    /**
     * Later on the current notice (or OK on a result). Retains [state]: an available or downloaded release stays
     * available; its automatic notice is suppressed for 24 hours. With [sequence], only that notice is dismissed.
     */
    fun dismiss(sequence: Long? = null) {
        val current = _notice.value ?: return
        if (sequence != null && current.sequence != sequence) return
        _notice.value = null
        current.outcome.release?.let { suppress(it.id) }
    }

    /**
     * Re-evaluates freshly fetched Play info (the Play flow fetches it before starting consent) and returns the
     * outcome; [UpdateState.Available] with a FLEXIBLE-eligible [UpdateDestination.Play] may start the in-app flow.
     */
    fun revalidatePlay(status: PlayUpdateStatus): UpdateState {
        val outcome = playOutcome(status)
        if (!(outcome == UpdateState.Unavailable && _state.value.inProgress)) _state.value = outcome
        return outcome
    }

    /** Presents an explicitly requested action's fresh result without making a second store query. */
    fun showCurrentResult() {
        emitNotice(manual = true, outcome = _state.value)
    }

    /** The Play consent flow (or a store/APK handoff about to leave the app) took over: clear the notice. */
    fun onUpdateFlowStarted() {
        _notice.value = null
    }

    /** The user accepted Play's consent: the flexible download starts. */
    fun onUpdateFlowAccepted() {
        val release = playRelease() ?: return
        _notice.value = null
        if (_state.value !is UpdateState.Downloading) _state.value = UpdateState.Downloading(release, 0, 0)
    }

    /** The user cancelled consent or the download: the release stays available, its automatic notice suppressed. */
    fun onUpdateFlowCancelled() {
        val release = _state.value.release ?: return
        _notice.value = null
        suppress(release.id)
        _state.value = UpdateState.Available(release)
    }

    /**
     * Starting or finishing the update failed. A failed restart returns to downloaded; anything else returns to
     * available, so the user can retry. Nothing is suppressed.
     */
    fun onUpdateFailed() {
        val current = _state.value
        val release = current.release
        if (release != null) {
            _state.value = if (current is UpdateState.Installing) {
                UpdateState.Downloaded(release)
            } else {
                UpdateState.Available(release)
            }
        }
        emitNotice(manual = true, outcome = UpdateState.Unavailable, problem = UpdateProblem.INSTALL)
    }

    /**
     * The release was handed to the browser (APK) or the Play listing, or the person went to Android's settings to
     * allow installs: suppress its automatic notice.
     */
    fun onExternalUpdateStarted() {
        val release = _notice.value?.outcome?.release ?: _state.value.release ?: return
        _notice.value = null
        suppress(release.id)
    }

    fun onExternalOpenFailed() {
        emitNotice(manual = true, outcome = UpdateState.Unavailable, problem = UpdateProblem.OPEN)
    }

    /**
     * A Play `InstallState` from the Play flow's listener. Ignored until a Play release is known
     * ([restoreInstallState] supplies it after recreation).
     */
    fun onInstallState(installStatus: Int, bytesDownloaded: Long, totalBytesToDownload: Long) {
        val current = _state.value
        val release = playRelease() ?: return
        when (installStatus) {
            InstallStatus.PENDING, InstallStatus.DOWNLOADING ->
                _state.value = UpdateState.Downloading(release, bytesDownloaded, totalBytesToDownload)
            InstallStatus.DOWNLOADED -> if (current !is UpdateState.Downloaded) {
                val downloaded = UpdateState.Downloaded(release)
                _state.value = downloaded
                // The user asked for this download in this session: announce it regardless of suppression.
                emitNotice(manual = false, outcome = downloaded)
            }
            InstallStatus.INSTALLING -> _state.value = UpdateState.Installing(release)
            InstallStatus.FAILED -> onUpdateFailed()
            InstallStatus.CANCELED -> onUpdateFlowCancelled()
            InstallStatus.INSTALLED -> {
                _state.value = UpdateState.UpToDate
                _notice.value = null
            }
            else -> Unit
        }
    }

    /** Explicit "Restart to update": true when a downloaded update may now be completed. */
    fun markInstalling(): Boolean {
        val current = _state.value as? UpdateState.Downloaded ?: return false
        _notice.value = null
        _state.value = UpdateState.Installing(current.release)
        return true
    }

    // ---- An APK installation updating itself ----

    /** Process start: keeps the daily job scheduled while this installation updates itself. */
    fun start() {
        if (updatesItself && _automatic.value) self?.scheduleDaily()
    }

    /** The Settings switch. Off is exactly the behaviour without self-updating: nothing downloaded, nothing scheduled. */
    fun setAutomatic(on: Boolean) {
        val self = self ?: return
        if (_automatic.value == on) return
        prefs.edit().putBoolean(KEY_AUTOMATIC, on).apply()
        _automatic.value = on
        if (on) {
            self.scheduleDaily()
            remember(_state.value)
            continueAutomatically()
            return
        }
        self.cancelJobs()
        transfer?.cancel()
        transfer = null
        val current = _state.value
        val release = current.release
        if (release?.channel == UpdateChannel.APK && (current is UpdateState.Downloading || current is UpdateState.Downloaded)) {
            _state.value = UpdateState.Available(release)
        }
        forgetFound()
        self.discard(null)
    }

    /** How the notice for [release] offers it at this moment; [manual] is the notice's own flag. */
    fun apkOffer(release: AvailableRelease, manual: Boolean): ApkOffer = when {
        !automates(release) -> ApkOffer.BROWSER
        !manual && needsPermission() -> ApkOffer.ALLOW
        else -> ApkOffer.DOWNLOAD
    }

    /** Explicit Update on an [ApkOffer.DOWNLOAD] notice: downloads now, on whatever network there is. */
    fun download() {
        val current = _state.value
        _notice.value = null
        when (current) {
            is UpdateState.Available -> startDownload(current.release, requested = true)
            is UpdateState.Downloading -> if (transfer?.isActive == true) {
                transferRequested = true
                _state.value = current.copy(quiet = false)
            }
            else -> Unit
        }
    }

    /**
     * Explicit "Restart to update" for a downloaded APK. Installs now, unless that would cut off a call, unsent
     * text or an upload: then a notice names it and the update stays downloaded.
     */
    fun restartToUpdate() {
        val self = self ?: return
        val release = (_state.value as? UpdateState.Downloaded)?.release?.takeIf { it.channel == UpdateChannel.APK } ?: return
        val blocker = self.blocker()
        if (blocker != null) {
            emitNotice(manual = true, outcome = UpdateState.Unavailable, blocker = blocker)
            return
        }
        _notice.value = null
        install(release, byUser = true)
    }

    /** The last screen left: a downloaded update installs about five minutes from now, unless someone comes back. */
    fun onAppStopped() {
        val release = (_state.value as? UpdateState.Downloaded)?.release ?: return
        if (installsUnattended(release)) self?.scheduleInstall()
    }

    fun onAppStarted() {
        self?.cancelInstall()
    }

    /**
     * The daily job, and the one waiting for an unmetered network: the check when it is due, then the download and
     * the install as far as the network, the permission and the app's use allow. True asks to be run again soon.
     */
    suspend fun runInBackground(): Boolean {
        if (!updatesItself || !_automatic.value) return false
        transferInterrupted = false
        check(manual = false)
        continueAutomatically()
        transfer?.join()
        if (installWhenIdle()) self?.scheduleInstall()
        return transferInterrupted
    }

    /** The install job. Installs a downloaded update unless the app is in use; true asks for another try later. */
    suspend fun installWhenIdle(): Boolean {
        val self = self ?: return false
        val release = (_state.value as? UpdateState.Downloaded)?.release ?: return false
        if (!installsUnattended(release)) return false
        // In front, the next departure schedules the job again.
        if (self.inFront) return false
        val blocker = self.blocker()
        if (blocker != null) {
            AppLog.i(TAG, "updates: ${release.id} waits, the app is in use ($blocker)")
            return true
        }
        install(release, byUser = false)
        installing?.join()
        return false
    }

    /**
     * Android's answer for the committed [session]. A cancelled one stays downloaded; a failure counts against the
     * release and, when the app is on screen, is reported. Success ends this process before it could be told.
     */
    fun onInstallResult(session: Int, status: Int) {
        if (installSession != null && session != installSession) return // an older session, abandoned since
        installSession = null
        confirming = false
        if (status == PackageInstaller.STATUS_SUCCESS) return
        prefs.edit().remove(KEY_RESTORE_CONNECTION).apply()
        val current = _state.value
        val release = current.release?.takeIf { it.channel == UpdateChannel.APK } ?: return
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            if (current is UpdateState.Installing) _state.value = UpdateState.Downloaded(release)
            return
        }
        AppLog.w(TAG, "updates: installing ${release.id} failed with status $status")
        installFailed(release, unusable = status == PackageInstaller.STATUS_FAILURE_INVALID)
    }

    /**
     * Android wants the person to confirm the committed install. True when the app is on screen, where the caller
     * opens the confirmation; otherwise the caller posts "Update ready", the update returns to downloaded, and from
     * now on this release waits for "Restart to update" like on a phone that can't install silently.
     */
    fun onInstallNeedsConfirmation(): Boolean {
        val self = self ?: return false
        if (self.inFront) {
            confirming = true
            return true
        }
        val release = _state.value.release?.takeIf { it.channel == UpdateChannel.APK } ?: return false
        prefs.edit().putString(KEY_CONFIRMED_RELEASE, release.id).apply()
        if (_state.value is UpdateState.Installing) _state.value = UpdateState.Downloaded(release)
        return false
    }

    /** After the app replaced itself: whether its own install began while the connections were running. Asked once. */
    fun takeConnectionRestore(): Boolean {
        val code = prefs.getInt(KEY_RESTORE_CONNECTION, 0)
        if (code != 0) prefs.edit().remove(KEY_RESTORE_CONNECTION).apply()
        return code == installedVersionCode
    }

    /** A release the app itself can still bring in: it has a digest and hasn't failed [MAX_FAILURES] times. */
    private fun selfInstalls(release: AvailableRelease): Boolean =
        self != null && (release.destination as? UpdateDestination.Apk)?.file != null &&
            (prefs.getString(KEY_FAILED_RELEASE, null) != release.id || prefs.getInt(KEY_FAILURES, 0) < MAX_FAILURES)

    /** [selfInstalls], with the switch on. */
    private fun automates(release: AvailableRelease): Boolean = _automatic.value && selfInstalls(release)

    /** Android 12 and newer install without a tap, once the person allowed IRC Fiber to install apps. */
    private fun needsPermission(): Boolean = sdkInt >= Build.VERSION_CODES.S && self?.installAllowed == false

    /** Installing [release] takes a tap: an older Android, no permission, or Android asked to confirm it before. */
    private fun needsTap(release: AvailableRelease): Boolean =
        sdkInt < Build.VERSION_CODES.S || self?.installAllowed != true ||
            prefs.getString(KEY_CONFIRMED_RELEASE, null) == release.id

    private fun installsUnattended(release: AvailableRelease): Boolean =
        automates(release) && !needsTap(release) && !isHeld(release.id)

    /**
     * Moves a known APK release forward without asking, as far as the switch, the permission and the network allow:
     * the one-time permission notice, the download on an unmetered network, "Update ready" where a tap is needed.
     */
    private fun continueAutomatically() {
        val self = self ?: return
        val current = _state.value
        val release = current.release?.takeIf(::automates) ?: return
        when (current) {
            is UpdateState.Available -> when {
                needsPermission() -> if (!isSuppressed(release.id)) automaticNotice(current)
                isHeld(release.id) -> Unit
                self.metered -> self.scheduleDownload()
                else -> startDownload(release, requested = false)
            }
            is UpdateState.Downloaded -> if (needsTap(release) && !isSuppressed(release.id)) automaticNotice(current)
            else -> Unit
        }
    }

    private fun startDownload(release: AvailableRelease, requested: Boolean) {
        val self = self ?: return
        val destination = release.destination as? UpdateDestination.Apk ?: return
        val file = destination.file ?: return
        if (transfer?.isActive == true) return
        transferRequested = requested
        AppLog.i(TAG, "updates: downloading ${release.id}" + if (requested) " on request" else "")
        _state.value = UpdateState.Downloading(release, self.partial(release.versionCode), file.size, quiet = !requested)
        transfer = scope.launch {
            val failure = try {
                self.download(destination.url, release.versionCode, file) { bytes ->
                    scope.launch { onDownloadProgress(release, bytes) }
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                e
            }
            transfer = null
            if ((_state.value as? UpdateState.Downloading)?.release != release) return@launch
            when (failure) {
                null -> onDownloaded(release)
                is ApkRejectedException -> {
                    AppLog.w(TAG, "updates: ${release.id} rejected: ${failure.message}")
                    recordFailure(release.id)
                    _state.value = UpdateState.Available(release)
                    if (transferRequested) emitNotice(manual = true, outcome = UpdateState.Unavailable, problem = UpdateProblem.INSTALL)
                }
                else -> {
                    AppLog.w(TAG, "updates: download of ${release.id} interrupted", failure)
                    _state.value = UpdateState.Available(release)
                    if (transferRequested) {
                        emitNotice(manual = true, outcome = UpdateState.Unavailable, problem = UpdateProblem.INSTALL)
                    } else {
                        transferInterrupted = true
                    }
                }
            }
        }
    }

    private fun onDownloadProgress(release: AvailableRelease, bytes: Long) {
        val current = _state.value as? UpdateState.Downloading ?: return
        if (current.release != release || transfer?.isActive != true) return
        if (!transferRequested && self?.metered == true) {
            // Wi-Fi went away under an automatic download: keep the bytes and wait for it to return.
            transfer?.cancel()
            transfer = null
            _state.value = UpdateState.Available(release)
            self.scheduleDownload()
            return
        }
        _state.value = current.copy(bytesDownloaded = bytes)
    }

    private fun onDownloaded(release: AvailableRelease) {
        AppLog.i(TAG, "updates: ${release.id} downloaded and verified")
        val downloaded = UpdateState.Downloaded(release)
        _state.value = downloaded
        when {
            // The person asked for this download in this session: announce it regardless of suppression.
            transferRequested -> emitNotice(manual = false, outcome = downloaded)
            needsTap(release) -> if (!isSuppressed(release.id)) automaticNotice(downloaded)
            self?.inFront == false && installsUnattended(release) -> self.scheduleInstall()
        }
    }

    private fun install(release: AvailableRelease, byUser: Boolean) {
        val self = self ?: return
        val file = (release.destination as? UpdateDestination.Apk)?.file ?: return
        if (installing?.isActive == true) return
        val apk = self.ready(release.versionCode, file)
        if (apk == null) {
            // Android emptied the cache since the download.
            _state.value = UpdateState.Available(release)
            if (byUser) startDownload(release, requested = true) else continueAutomatically()
            return
        }
        _state.value = UpdateState.Installing(release)
        // Staging abandons older sessions, whose late answers must not be taken for this one's.
        installSession = STAGING
        installing = scope.launch {
            var session: Int? = null
            try {
                session = self.stage(apk)
                // Staging takes a moment, in which someone may have come back.
                if (!byUser && (self.inFront || self.blocker() != null)) {
                    self.abandon(session)
                    installSession = null
                    _state.value = UpdateState.Downloaded(release)
                    return@launch
                }
                installSession = session
                if (!byUser) hold(release.id)
                // Written through before the commit: a successful install ends this process.
                prefs.edit().putInt(KEY_RESTORE_CONNECTION, if (self.connected) release.versionCode else 0).commit()
                AppLog.i(TAG, "updates: installing ${release.id}" + if (byUser) " on request" else " while not in use")
                self.commit(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "updates: ${release.id} could not be handed to Android", e)
                installSession = null
                prefs.edit().remove(KEY_RESTORE_CONNECTION).apply()
                session?.let { runCatching { self.abandon(it) } }
                installFailed(release, unusable = false)
            } finally {
                installing = null
            }
        }
    }

    /** Counts the failure; the download is kept for another try unless it is [unusable] or this was the last one. */
    private fun installFailed(release: AvailableRelease, unusable: Boolean) {
        val self = self ?: return
        recordFailure(release.id)
        val file = (release.destination as? UpdateDestination.Apk)?.file
        val kept = !unusable && selfInstalls(release) && file != null && self.ready(release.versionCode, file) != null
        if (!kept) self.discard(null)
        _state.value = if (kept) UpdateState.Downloaded(release) else UpdateState.Available(release)
        if (self.inFront) emitNotice(manual = true, outcome = UpdateState.Unavailable, problem = UpdateProblem.INSTALL)
    }

    private fun recordFailure(releaseId: String) {
        val failures = if (prefs.getString(KEY_FAILED_RELEASE, null) == releaseId) prefs.getInt(KEY_FAILURES, 0) else 0
        prefs.edit().putString(KEY_FAILED_RELEASE, releaseId).putInt(KEY_FAILURES, failures + 1).apply()
        hold(releaseId)
    }

    /** No automatic download or install of [releaseId] for the next 24 hours. */
    private fun hold(releaseId: String) {
        prefs.edit().putString(KEY_HELD_RELEASE, releaseId).putLong(KEY_HELD_AT, now()).apply()
    }

    private fun isHeld(releaseId: String): Boolean {
        if (prefs.getString(KEY_HELD_RELEASE, null) != releaseId) return false
        val at = prefs.getLong(KEY_HELD_AT, 0)
        val time = now()
        return time >= at && time - at < INTERVAL_MILLIS
    }

    /** Saves the release a check found, or forgets it once nothing newer than this version is left to bring in. */
    private fun remember(state: UpdateState) {
        val self = self ?: return
        when (state) {
            is UpdateState.Available -> if (automates(state.release)) saveFound(state.release)
            UpdateState.UpToDate, is UpdateState.RequiresOs -> {
                forgetFound()
                self.discard(null)
            }
            else -> Unit
        }
    }

    private fun saveFound(release: AvailableRelease) {
        val destination = release.destination as? UpdateDestination.Apk ?: return
        val file = destination.file ?: return
        prefs.edit()
            .putInt(KEY_FOUND_CODE, release.versionCode)
            .putString(KEY_FOUND_NAME, release.versionName)
            .putString(KEY_FOUND_URL, destination.url)
            .putLong(KEY_FOUND_SIZE, file.size)
            .putString(KEY_FOUND_SHA256, file.sha256)
            .apply()
    }

    private fun forgetFound() {
        prefs.edit()
            .remove(KEY_FOUND_CODE).remove(KEY_FOUND_NAME).remove(KEY_FOUND_URL)
            .remove(KEY_FOUND_SIZE).remove(KEY_FOUND_SHA256)
            .apply()
    }

    /**
     * A new process continues where the last one stopped: the saved release is available again, or downloaded when
     * its verified file is still there. Anything saved for this version or an older one is cleared with its files.
     */
    private fun restoreFound() {
        val self = self ?: return
        if (!_automatic.value) return
        val code = prefs.getInt(KEY_FOUND_CODE, 0)
        val url = prefs.getString(KEY_FOUND_URL, null)
        val sha256 = prefs.getString(KEY_FOUND_SHA256, null)
        if (code <= installedVersionCode || url == null || sha256 == null) {
            forgetFound()
            self.discard(null)
            return
        }
        val file = ApkFile(prefs.getLong(KEY_FOUND_SIZE, 0), sha256)
        val release = AvailableRelease(code, prefs.getString(KEY_FOUND_NAME, null), UpdateDestination.Apk(url, file))
        _state.value = if (self.ready(code, file) != null) UpdateState.Downloaded(release) else UpdateState.Available(release)
    }

    private fun launchCheck(manual: Boolean): Flight {
        val flight = Flight(manual)
        inFlight = flight
        _checking.value = true
        if (!_state.value.inProgress) _state.value = UpdateState.Checking
        flight.job = scope.launch {
            try {
                publish(resolve(), flight.manual)
            } finally {
                if (inFlight === flight) inFlight = null
                _checking.value = false
                if (_state.value == UpdateState.Checking) _state.value = UpdateState.Idle // cancelled before a result
            }
        }
        return flight
    }

    private suspend fun resolve(): UpdateState {
        val channel = try {
            resolveChannel()
        } catch (e: Exception) {
            AppLog.w(TAG, "updates: install channel unavailable", e)
            return UpdateState.Unavailable
        }
        return when (channel) {
            UpdateChannel.PLAY -> bounded("Play update info") { queryPlay() }?.let(::playOutcome)
            UpdateChannel.APK -> bounded("APK release") { apkLookup() }?.let(::apkOutcome)
        } ?: UpdateState.Unavailable
    }

    private fun publish(outcome: UpdateState, manual: Boolean) {
        val settled = settle(outcome)
        _state.value = settled
        remember(settled)
        val release = settled.release
        when {
            // A failed check is reported as such even while a known update is kept.
            manual -> emitNotice(manual = true, outcome = if (outcome == UpdateState.Unavailable) outcome else settled)
            release != null && automates(release) -> Unit
            (settled is UpdateState.Available || settled is UpdateState.Downloaded) &&
                release != null && !isSuppressed(release.id) -> automaticNotice(settled)
        }
        continueAutomatically()
    }

    /**
     * The state after a check. A failed query doesn't erase a download already reported, nor an update this
     * installation is bringing in by itself; the same APK release found again doesn't restart its download. A newer
     * one replaces it.
     */
    private fun settle(outcome: UpdateState): UpdateState {
        val current = _state.value
        val known = current.release
        val found = (outcome as? UpdateState.Available)?.release
        return when {
            outcome == UpdateState.Unavailable && (current.inProgress || known != null && automates(known)) -> current
            found == null || known == null || !current.inProgress || known.channel != UpdateChannel.APK -> outcome
            found.id == known.id || current is UpdateState.Installing -> current
            else -> {
                transfer?.cancel()
                transfer = null
                outcome
            }
        }
    }

    /** Play is authoritative: only a strictly higher code is offered; UNKNOWN or inconsistent info is unavailable. */
    private fun playOutcome(status: PlayUpdateStatus): UpdateState {
        val newer = status.availableVersionCode > installedVersionCode
        val release = AvailableRelease(
            versionCode = status.availableVersionCode,
            versionName = null,
            destination = UpdateDestination.Play(status.flexibleAllowed),
        )
        if (newer) {
            when (status.installStatus) {
                InstallStatus.DOWNLOADED -> return UpdateState.Downloaded(release)
                InstallStatus.PENDING, InstallStatus.DOWNLOADING ->
                    return UpdateState.Downloading(release, status.bytesDownloaded, status.totalBytesToDownload)
                InstallStatus.INSTALLING -> return UpdateState.Installing(release)
            }
        }
        return when (status.updateAvailability) {
            UpdateAvailability.UPDATE_AVAILABLE -> if (newer) UpdateState.Available(release) else UpdateState.Unavailable
            UpdateAvailability.UPDATE_NOT_AVAILABLE -> UpdateState.UpToDate
            else -> UpdateState.Unavailable
        }
    }

    private fun apkOutcome(release: ApkRelease): UpdateState = when {
        release.versionCode <= installedVersionCode -> UpdateState.UpToDate
        release.minSdk > sdkInt -> UpdateState.RequiresOs(release.versionCode, release.versionName, release.minSdk)
        else -> UpdateState.Available(
            AvailableRelease(
                release.versionCode, release.versionName, UpdateDestination.Apk(release.apkUrl, release.file),
            ),
        )
    }

    /** [block] within the 15-second query timeout; null on failure or timeout. */
    private suspend fun <T : Any> bounded(what: String, block: suspend () -> T): T? = try {
        withTimeoutOrNull(queryTimeoutMillis) { block() }
            .also { if (it == null) AppLog.w(TAG, "updates: $what timed out") }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive() // our own cancellation propagates; a stray one is a failure
        AppLog.w(TAG, "updates: $what cancelled", e)
        null
    } catch (e: Exception) {
        AppLog.w(TAG, "updates: $what failed", e)
        null
    }

    private fun playRelease(): AvailableRelease? = _state.value.release?.takeIf { it.channel == UpdateChannel.PLAY }

    /** An automatic notice, unless the same outcome is already waiting to be presented. */
    private fun automaticNotice(outcome: UpdateState) {
        val pending = _notice.value
        if (pending?.manual == true) return
        if (pending != null && !pending.manual && pending.outcome == outcome) return
        emitNotice(manual = false, outcome = outcome)
    }

    private fun emitNotice(
        manual: Boolean,
        outcome: UpdateState,
        problem: UpdateProblem? = null,
        blocker: UpdateBlocker? = null,
    ) {
        _notice.value = UpdateNotice(++sequence, manual, outcome, problem, blocker)
    }

    /** Records this automatic attempt before any query; false when DEBUG-disabled or within 24 hours of the last. */
    private fun claimAutomaticAttempt(): Boolean {
        if (!automaticChecks) return false
        val time = now()
        if (prefs.contains(KEY_LAST_AUTOMATIC_ATTEMPT)) {
            val last = prefs.getLong(KEY_LAST_AUTOMATIC_ATTEMPT, 0)
            // A clock behind the last attempt permits this one, which then becomes the new reference.
            if (time >= last && time - last < INTERVAL_MILLIS) return false
        }
        prefs.edit().putLong(KEY_LAST_AUTOMATIC_ATTEMPT, time).apply()
        return true
    }

    private fun suppress(releaseId: String) {
        prefs.edit()
            .putString(KEY_LAST_OFFERED_RELEASE, releaseId)
            .putLong(KEY_LAST_OFFERED_AT, now())
            .apply()
    }

    /** Within 24 hours of Later/cancel/handoff for [releaseId]; a clock moved behind that time ends suppression. */
    private fun isSuppressed(releaseId: String): Boolean {
        if (prefs.getString(KEY_LAST_OFFERED_RELEASE, null) != releaseId) return false
        if (!prefs.contains(KEY_LAST_OFFERED_AT)) return false
        val at = prefs.getLong(KEY_LAST_OFFERED_AT, 0)
        val time = now()
        return time >= at && time - at < INTERVAL_MILLIS
    }

    /** Installer metadata only; the activity flow uses this to avoid binding Play for APK installs. */
    internal fun channelForFlow(): UpdateChannel = resolveChannel()

    companion object {
        const val FILE = "app_updates"
        const val KEY_LAST_AUTOMATIC_ATTEMPT = "lastAutomaticAttempt"
        const val KEY_LAST_OFFERED_RELEASE = "lastOfferedRelease"
        const val KEY_LAST_OFFERED_AT = "lastOfferedAt"
        const val KEY_AUTOMATIC = "automatic"
        const val KEY_FOUND_CODE = "foundCode"
        const val KEY_FOUND_NAME = "foundName"
        const val KEY_FOUND_URL = "foundUrl"
        const val KEY_FOUND_SIZE = "foundSize"
        const val KEY_FOUND_SHA256 = "foundSha256"
        const val KEY_HELD_RELEASE = "heldRelease"
        const val KEY_HELD_AT = "heldAt"
        const val KEY_FAILED_RELEASE = "failedRelease"
        const val KEY_FAILURES = "failures"
        const val KEY_CONFIRMED_RELEASE = "confirmedRelease"
        const val KEY_RESTORE_CONNECTION = "restoreConnection"
        const val MAX_FAILURES = 3
        private const val STAGING = -1
        const val INTERVAL_MILLIS = 24L * 60 * 60 * 1000
        const val QUERY_TIMEOUT_MILLIS = 15_000L
        const val PLAY_STORE_PACKAGE = "com.android.vending"
        private const val TAG = "FiberIRC.updates"
    }
}

private val UpdateState.inProgress: Boolean
    get() = this is UpdateState.Downloading || this is UpdateState.Downloaded || this is UpdateState.Installing

private val UpdateState.release: AvailableRelease?
    get() = when (this) {
        is UpdateState.Available -> release
        is UpdateState.Downloading -> release
        is UpdateState.Downloaded -> release
        is UpdateState.Installing -> release
        else -> null
    }

/**
 * Play when `com.android.vending` installed this package, otherwise APK. Lookup errors propagate (→ unavailable),
 * never a channel switch.
 */
internal fun installChannel(context: Context): UpdateChannel {
    val packageManager = context.packageManager
    val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    } else {
        @Suppress("DEPRECATION") packageManager.getInstallerPackageName(context.packageName)
    }
    return if (installer == AppUpdates.PLAY_STORE_PACKAGE) UpdateChannel.PLAY else UpdateChannel.APK
}

/** Awaits a Play [Task] without a main-looper hop; failures and cancellation throw. */
internal suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener(Executor(Runnable::run)) { task ->
        val error = task.exception
        when {
            error != null -> cont.resumeWithException(error)
            task.isCanceled -> cont.resumeWithException(IllegalStateException("Play task cancelled"))
            else -> cont.resume(task.result)
        }
    }
}
