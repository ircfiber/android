package com.kevinpostal.fiberirc.data.update

import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import android.content.pm.PackageInstaller
import com.kevinpostal.fiberirc.data.prefs.MemoryPrefs
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdatesTest {
    private val prefs = MemoryPrefs()
    private var clock = T0
    private var channel: () -> UpdateChannel = { UpdateChannel.APK }
    private var apk: suspend () -> ApkRelease = { throw AssertionError("APK lookup not expected") }
    private var play: suspend () -> PlayUpdateStatus = { throw AssertionError("Play query not expected") }
    private var apkCalls = 0
    private var playCalls = 0
    private val device = FakeSelfUpdater()

    private fun TestScope.updates(
        automatic: Boolean = true,
        self: SelfUpdater? = null,
        sdk: Int = DEVICE_SDK,
    ) = AppUpdates(
        prefs = prefs,
        scope = backgroundScope,
        automaticChecks = automatic,
        installedVersionCode = INSTALLED_CODE,
        sdkInt = sdk,
        resolveChannel = { channel() },
        playManager = lazy<AppUpdateManager> { throw AssertionError("checks reach Play only through queryPlay") },
        apkLookup = { apkCalls++; apk() },
        queryPlay = { playCalls++; play() },
        now = { clock },
        self = self,
    )

    /** A release found by an automatic check, taken as far as the device allows by itself. */
    private suspend fun TestScope.found(updates: AppUpdates, code: Int = 3) {
        apk = { selfRelease(code) }
        updates.check(manual = false)
        runCurrent()
    }

    // ---- APK channel ----

    @Test fun apkHigherCodeOffersPinnedReleaseAutomatically() = runTest {
        apk = { apkRelease(3) }
        val updates = updates()

        updates.check(manual = false)

        val expected = AvailableRelease(3, "1.0.3", UpdateDestination.Apk(apkUrl(3)))
        assertEquals(UpdateState.Available(expected), updates.state.value)
        assertEquals("apk:3", expected.id)
        assertEquals(UpdateNotice(1, manual = false, outcome = UpdateState.Available(expected)), updates.notice.value)
    }

    @Test fun apkEqualAndLowerCodesAreUpToDate() = runTest {
        val updates = updates()

        apk = { apkRelease(INSTALLED_CODE) }
        updates.check(manual = true)
        assertEquals(UpdateState.UpToDate, updates.state.value)
        assertEquals(UpdateNotice(1, manual = true, outcome = UpdateState.UpToDate), updates.notice.value)

        apk = { apkRelease(INSTALLED_CODE - 1) }
        updates.check(manual = true)
        assertEquals(UpdateState.UpToDate, updates.state.value)
        assertEquals(UpdateNotice(2, manual = true, outcome = UpdateState.UpToDate), updates.notice.value)
    }

    @Test fun apkHigherCodeNeedingNewerSdkRequiresOs() = runTest {
        apk = { apkRelease(3, minSdk = DEVICE_SDK + 1) }
        val updates = updates()

        updates.check(manual = false)
        val requires = UpdateState.RequiresOs(3, "1.0.3", DEVICE_SDK + 1)
        assertEquals(requires, updates.state.value)
        assertNull("automatic requires-OS stays silent", updates.notice.value)

        updates.check(manual = true)
        assertEquals(UpdateNotice(1, manual = true, outcome = requires), updates.notice.value)
    }

    @Test fun apkSupportedSdkBoundaryIsOffered() = runTest {
        apk = { apkRelease(3, minSdk = DEVICE_SDK) }
        val updates = updates()

        updates.check(manual = true)

        assertTrue(updates.state.value is UpdateState.Available)
    }

    @Test fun apkLookupFailureIsUnavailableSilentAutomaticallyReportedManually() = runTest {
        apk = { throw ApkReleaseUnavailableException("rate limited") }
        val updates = updates()

        updates.check(manual = false)
        assertEquals(UpdateState.Unavailable, updates.state.value)
        assertNull(updates.notice.value)

        updates.check(manual = true)
        assertEquals(UpdateNotice(1, manual = true, outcome = UpdateState.Unavailable), updates.notice.value)
    }

    // ---- Channel resolution and Play authority ----

    @Test fun failedChannelResolutionIsUnavailableWithoutAnyQuery() = runTest {
        channel = { throw IllegalStateException("package manager died") }
        apk = { apkRelease(3) }
        val updates = updates()

        updates.check(manual = true)

        assertEquals(UpdateState.Unavailable, updates.state.value)
        assertEquals(0, apkCalls)
        assertEquals(0, playCalls)
    }

    @Test fun playErrorsNeverFallBackToApk() = runTest {
        channel = { UpdateChannel.PLAY }
        apk = { apkRelease(9) }
        val updates = updates()

        play = { throw IOException("Play Store unavailable") }
        updates.check(manual = true)
        assertEquals(UpdateState.Unavailable, updates.state.value)

        play = { playStatus(UpdateAvailability.UNKNOWN, availableCode = 0) }
        updates.check(manual = true)
        assertEquals(UpdateState.Unavailable, updates.state.value)

        assertEquals(2, playCalls)
        assertEquals(0, apkCalls)
    }

    @Test fun playQueryTimesOutAfterFifteenSeconds() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { awaitCancellation() }
        val updates = updates()

        updates.check(manual = true)

        assertEquals(UpdateState.Unavailable, updates.state.value)
        assertEquals(AppUpdates.QUERY_TIMEOUT_MILLIS, testScheduler.currentTime)
        assertEquals(0, apkCalls)
    }

    @Test fun playAvailabilityStatesMapToUpdateStates() = runTest {
        channel = { UpdateChannel.PLAY }
        val updates = updates()
        fun outcomeOf(status: PlayUpdateStatus): UpdateState {
            return updates.revalidatePlay(status)
        }

        val flexible = AvailableRelease(3, null, UpdateDestination.Play(flexibleAllowed = true))
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, flexible = true) }
        updates.check(manual = true)
        assertEquals(UpdateState.Available(flexible), updates.state.value)
        assertEquals("play:3", flexible.id)

        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, flexible = false) }
        updates.check(manual = true)
        assertEquals(
            UpdateState.Available(AvailableRelease(3, null, UpdateDestination.Play(flexibleAllowed = false))),
            updates.state.value,
        )

        play = { playStatus(UpdateAvailability.UPDATE_NOT_AVAILABLE, INSTALLED_CODE) }
        updates.check(manual = true)
        assertEquals(UpdateState.UpToDate, updates.state.value)

        // Play claims availability without a higher code: inconsistent, never offered.
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, INSTALLED_CODE) }
        updates.check(manual = true)
        assertEquals(UpdateState.Unavailable, updates.state.value)

        assertEquals(
            UpdateState.Downloading(flexible.copy(destination = UpdateDestination.Play(false)), 40, 160),
            outcomeOf(playStatus(UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS, 3,
                installStatus = InstallStatus.DOWNLOADING, flexible = false, bytes = 40, total = 160)),
        )
        assertEquals(0.25f, (updates.state.value as UpdateState.Downloading).progress)
        assertEquals(
            UpdateState.Downloaded(flexible),
            outcomeOf(playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.DOWNLOADED)),
        )
        // A stale DOWNLOADED for a code that isn't newer is not an update.
        assertEquals(
            UpdateState.UpToDate,
            outcomeOf(playStatus(UpdateAvailability.UPDATE_NOT_AVAILABLE, INSTALLED_CODE, InstallStatus.DOWNLOADED)),
        )
        assertEquals(0, apkCalls)
    }

    // ---- Automatic throttle ----

    @Test fun automaticAttemptIsRecordedBeforeFetchAndThrottledFor24Hours() = runTest {
        var recordedAtFetch: Long? = null
        apk = {
            recordedAtFetch = prefs.map[AppUpdates.KEY_LAST_AUTOMATIC_ATTEMPT] as Long?
            apkRelease(INSTALLED_CODE)
        }
        val updates = updates()

        updates.check(manual = false)
        assertEquals(T0, recordedAtFetch)
        assertEquals(1, apkCalls)

        clock = T0 + DAY - 1
        updates.check(manual = false)
        assertEquals(1, apkCalls)
        assertEquals(T0, prefs.map[AppUpdates.KEY_LAST_AUTOMATIC_ATTEMPT])

        clock = T0 + DAY
        updates.check(manual = false)
        assertEquals(2, apkCalls)
        assertEquals(T0 + DAY, recordedAtFetch)
    }

    @Test fun backwardsClockPermitsOneAttemptThenRecordsIt() = runTest {
        apk = { apkRelease(INSTALLED_CODE) }
        val updates = updates()
        updates.check(manual = false)

        clock = T0 - HOUR
        updates.check(manual = false)
        assertEquals(2, apkCalls)
        assertEquals(T0 - HOUR, prefs.map[AppUpdates.KEY_LAST_AUTOMATIC_ATTEMPT])

        clock = T0 - HOUR + 1
        updates.check(manual = false)
        assertEquals(2, apkCalls)
    }

    @Test fun failedAutomaticAttemptStillCountsTowardInterval() = runTest {
        apk = { throw ApkReleaseUnavailableException("offline") }
        val updates = updates()

        updates.check(manual = false)
        clock = T0 + HOUR
        updates.check(manual = false)

        assertEquals(1, apkCalls)
    }

    @Test fun manualCheckBypassesIntervalWithoutMovingIt() = runTest {
        apk = { apkRelease(INSTALLED_CODE) }
        val updates = updates()
        updates.check(manual = false)

        clock = T0 + HOUR
        updates.check(manual = true)

        assertEquals(2, apkCalls)
        assertEquals(T0, prefs.map[AppUpdates.KEY_LAST_AUTOMATIC_ATTEMPT])
    }

    @Test fun disabledAutomaticChecksQueryNothingButManualWorks() = runTest {
        apk = { apkRelease(3) }
        val updates = updates(automatic = false)

        updates.check(manual = false)
        assertEquals(UpdateState.Idle, updates.state.value)
        assertEquals(0, apkCalls)
        assertTrue(prefs.map.isEmpty())

        updates.check(manual = true)
        assertTrue(updates.state.value is UpdateState.Available)
    }

    @Test fun disabledForegroundDoesNotProbePlayButManualCheckWorks() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3) }
        val updates = updates(automatic = false)
        updates.onForeground()
        assertEquals(UpdateState.Idle, updates.state.value)
        assertEquals(0, playCalls)
        assertTrue(prefs.map.isEmpty())
        updates.check(manual = true)
        assertTrue(updates.state.value is UpdateState.Available)
        assertEquals(1, playCalls)
    }

    // ---- Suppression ----

    @Test fun laterRetainsAvailabilityAndSuppressesThatReleaseFor24Hours() = runTest {
        apk = { apkRelease(3) }
        val updates = updates()
        updates.check(manual = false)
        val available = updates.state.value

        clock = T0 + HOUR
        updates.dismiss()
        assertEquals(available, updates.state.value)
        assertNull(updates.notice.value)
        assertEquals("apk:3", prefs.map[AppUpdates.KEY_LAST_OFFERED_RELEASE])
        assertEquals(T0 + HOUR, prefs.map[AppUpdates.KEY_LAST_OFFERED_AT])

        // Next automatic attempt is due, but the release is still suppressed.
        clock = T0 + DAY
        updates.check(manual = false)
        assertEquals(2, apkCalls)
        assertEquals(available, updates.state.value)
        assertNull(updates.notice.value)

        // Manual checks ignore suppression.
        updates.check(manual = true)
        assertEquals(UpdateNotice(2, manual = true, outcome = available), updates.notice.value)
        updates.dismiss()

        // Suppression expires 24 hours after the last Later.
        clock = T0 + 2 * DAY
        updates.check(manual = false)
        assertEquals(UpdateNotice(3, manual = false, outcome = available), updates.notice.value)
    }

    @Test fun suppressionIsPerChannelAndRelease() = runTest {
        apk = { apkRelease(3) }
        val updates = updates()
        updates.check(manual = false)
        clock = T0 + HOUR
        updates.dismiss() // apk:3 suppressed until T0 + DAY + HOUR

        apk = { apkRelease(4) }
        clock = T0 + DAY
        updates.check(manual = false)
        assertEquals(4, (updates.notice.value!!.outcome as UpdateState.Available).release.versionCode)
        clock = T0 + DAY + 2 * HOUR
        updates.dismiss() // apk:4 suppressed until T0 + 2 * DAY + 2 * HOUR
        assertEquals("apk:4", prefs.map[AppUpdates.KEY_LAST_OFFERED_RELEASE])

        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 4) }
        clock = T0 + 2 * DAY
        updates.check(manual = false)
        assertEquals("play:4", (updates.notice.value!!.outcome as UpdateState.Available).release.id)
    }

    @Test fun backwardsClockEndsSuppression() = runTest {
        apk = { apkRelease(3) }
        val updates = updates()
        updates.check(manual = false)
        updates.dismiss()

        clock = T0 - HOUR
        updates.check(manual = false)

        assertEquals(2, apkCalls)
        assertTrue(updates.notice.value!!.outcome is UpdateState.Available)
    }

    @Test fun dismissWithStaleSequenceKeepsNewerNotice() = runTest {
        apk = { apkRelease(INSTALLED_CODE) }
        val updates = updates()
        updates.check(manual = true)
        val first = updates.notice.value!!.sequence
        updates.check(manual = true)

        updates.dismiss(first)

        assertEquals(first + 1, updates.notice.value!!.sequence)
        assertFalse(prefs.map.containsKey(AppUpdates.KEY_LAST_OFFERED_RELEASE))
    }

    @Test fun identicalManualRechecksProduceDistinctNotices() = runTest {
        apk = { apkRelease(3) }
        val updates = updates()

        updates.check(manual = true)
        val first = updates.notice.value
        updates.dismiss()
        updates.check(manual = true)
        val second = updates.notice.value

        assertEquals(first!!.outcome, second!!.outcome)
        assertNotEquals(first, second)
    }

    // ---- Coalescing ----

    @Test fun concurrentChecksShareOneQueryAndUpgradeToManual() = runTest {
        val gate = CompletableDeferred<Unit>()
        apk = { gate.await(); apkRelease(INSTALLED_CODE) }
        val updates = updates()

        val automatic = launch { updates.check(manual = false) }
        val manual = launch { updates.check(manual = true) }
        val again = launch { updates.check(manual = true) }
        runCurrent()
        assertEquals(1, apkCalls)
        assertEquals(UpdateState.Checking, updates.state.value)
        assertTrue(updates.checking.value)
        assertEquals(T0, prefs.map[AppUpdates.KEY_LAST_AUTOMATIC_ATTEMPT])

        gate.complete(Unit)
        automatic.join(); manual.join(); again.join()

        assertEquals(1, apkCalls)
        assertFalse(updates.checking.value)
        assertEquals(UpdateNotice(1, manual = true, outcome = UpdateState.UpToDate), updates.notice.value)
    }

    @Test fun cancelledCallerDoesNotCancelSharedCheck() = runTest {
        val gate = CompletableDeferred<Unit>()
        apk = { gate.await(); apkRelease(3) }
        val updates = updates()

        val caller = launch { updates.check(manual = true) }
        runCurrent()
        caller.cancel()
        gate.complete(Unit)
        runCurrent()

        assertTrue(caller.isCancelled)
        assertEquals(1, apkCalls)
        assertTrue(updates.state.value is UpdateState.Available)
        assertEquals(UpdateNotice(1, manual = true, outcome = updates.state.value), updates.notice.value)
    }

    // ---- Play download lifecycle ----

    @Test fun dismissRetainsDownloadedUpdate() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.DOWNLOADED) }
        val updates = updates()

        updates.check(manual = false)
        val downloaded = updates.state.value
        assertTrue(downloaded is UpdateState.Downloaded)
        assertEquals(UpdateNotice(1, manual = false, outcome = downloaded), updates.notice.value)

        updates.dismiss()

        assertEquals(downloaded, updates.state.value)
        assertEquals("play:3", prefs.map[AppUpdates.KEY_LAST_OFFERED_RELEASE])
    }

    @Test fun foregroundRestoresDownloadedIndependentlyOfInterval() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3) }
        val updates = updates()
        updates.onForeground()
        assertTrue(updates.state.value is UpdateState.Available)
        assertEquals(1, playCalls) // one query covers availability and install state

        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.DOWNLOADED) }
        clock = T0 + HOUR
        updates.onForeground()

        val downloaded = UpdateState.Downloaded(AvailableRelease(3, null, UpdateDestination.Play(true)))
        assertEquals(downloaded, updates.state.value)
        assertEquals(downloaded, updates.notice.value!!.outcome)
        assertEquals(2, playCalls) // downloaded status is still queried inside the availability interval
        assertEquals(T0, prefs.map[AppUpdates.KEY_LAST_AUTOMATIC_ATTEMPT])
    }

    @Test fun restoreAfterLaterRestoresStateWithoutNotice() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.DOWNLOADED) }
        val updates = updates()
        updates.check(manual = false)
        updates.dismiss()
        val restoredBefore = updates.state.value

        clock = T0 + HOUR
        updates.restoreInstallState()

        assertEquals(restoredBefore, updates.state.value)
        assertNull(updates.notice.value)
    }

    @Test fun restoreIsANoOpForApkInstalls() = runTest {
        val updates = updates()

        updates.restoreInstallState()

        assertEquals(UpdateState.Idle, updates.state.value)
        assertEquals(0, playCalls)
        assertEquals(0, apkCalls)
    }

    @Test fun restoreShowsDownloadEndedElsewhere() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.DOWNLOADING) }
        val updates = updates()
        updates.check(manual = true)
        assertTrue(updates.state.value is UpdateState.Downloading)

        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.CANCELED) }
        updates.restoreInstallState()

        assertTrue(updates.state.value is UpdateState.Available)
    }

    @Test fun flexibleFlowProgressDownloadedAndExplicitRestart() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3) }
        val updates = updates()
        updates.check(manual = false)
        val release = (updates.state.value as UpdateState.Available).release

        updates.onUpdateFlowStarted()
        assertNull(updates.notice.value)
        updates.onUpdateFlowAccepted()
        assertEquals(UpdateState.Downloading(release, 0, 0), updates.state.value)
        assertNull((updates.state.value as UpdateState.Downloading).progress)

        updates.onInstallState(InstallStatus.DOWNLOADING, 30, 120)
        assertEquals(0.25f, (updates.state.value as UpdateState.Downloading).progress)

        assertFalse("restart needs a downloaded update", updates.markInstalling())

        updates.onInstallState(InstallStatus.DOWNLOADED, 120, 120)
        assertEquals(UpdateState.Downloaded(release), updates.state.value)
        val ready = updates.notice.value!!
        assertEquals(UpdateState.Downloaded(release), ready.outcome)
        updates.onInstallState(InstallStatus.DOWNLOADED, 120, 120)
        assertEquals("repeated callbacks don't re-announce", ready, updates.notice.value)

        assertTrue(updates.markInstalling())
        assertEquals(UpdateState.Installing(release), updates.state.value)
        assertNull(updates.notice.value)

        updates.onUpdateFailed()
        assertEquals(UpdateState.Downloaded(release), updates.state.value)
        assertEquals(UpdateProblem.INSTALL, updates.notice.value!!.problem)
        updates.dismiss()
        assertTrue(updates.markInstalling())
        updates.onInstallState(InstallStatus.INSTALLED, 120, 120)
        assertEquals(UpdateState.UpToDate, updates.state.value)
        assertNull(updates.notice.value)
    }

    @Test fun downloadFailurePermitsRetryWithoutSuppression() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3) }
        val updates = updates()
        updates.check(manual = false)
        val release = (updates.state.value as UpdateState.Available).release
        updates.onUpdateFlowAccepted()

        updates.onInstallState(InstallStatus.FAILED, 0, 0)

        assertEquals(UpdateState.Available(release), updates.state.value)
        assertFalse(prefs.map.containsKey(AppUpdates.KEY_LAST_OFFERED_RELEASE))
        assertEquals(UpdateProblem.INSTALL, updates.notice.value!!.problem)
        assertTrue(updates.notice.value!!.manual)
        updates.dismiss()
        clock = T0 + DAY
        updates.check(manual = false)
        assertEquals(UpdateState.Available(release), updates.notice.value!!.outcome)
    }

    @Test fun cancellingConsentSuppressesAndKeepsAvailable() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3) }
        val updates = updates()
        updates.check(manual = false)
        val release = (updates.state.value as UpdateState.Available).release

        clock = T0 + HOUR
        updates.onUpdateFlowCancelled()

        assertEquals(UpdateState.Available(release), updates.state.value)
        assertNull(updates.notice.value)
        assertEquals("play:3", prefs.map[AppUpdates.KEY_LAST_OFFERED_RELEASE])
        assertEquals(T0 + HOUR, prefs.map[AppUpdates.KEY_LAST_OFFERED_AT])
    }

    @Test fun externalHandoffSuppressesNotice() = runTest {
        apk = { apkRelease(3) }
        val updates = updates()
        updates.check(manual = true)

        updates.onExternalUpdateStarted()

        assertTrue(updates.state.value is UpdateState.Available)
        assertNull(updates.notice.value)
        assertEquals("apk:3", prefs.map[AppUpdates.KEY_LAST_OFFERED_RELEASE])
    }

    @Test fun externalOpenFailureRetainsAvailabilityAndAllowsManualRetry() = runTest {
        apk = { apkRelease(3) }
        val updates = updates()
        updates.check(manual = true)
        val available = updates.state.value
        updates.onExternalUpdateStarted()
        updates.onExternalOpenFailed()
        assertEquals(available, updates.state.value)
        assertEquals(UpdateProblem.OPEN, updates.notice.value!!.problem)
        updates.dismiss()
        updates.check(manual = true)
        assertEquals(available, updates.notice.value!!.outcome)
        assertNull(updates.notice.value!!.problem)
    }

    @Test fun automaticRestoreDoesNotReplacePendingManualResult() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { throw IOException("offline") }
        val updates = updates()
        updates.check(manual = true)
        val error = updates.notice.value
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.DOWNLOADED) }
        updates.onForeground()
        assertTrue(updates.state.value is UpdateState.Downloaded)
        assertEquals(error, updates.notice.value)
    }

    @Test fun failedCheckKeepsReportedDownload() = runTest {
        channel = { UpdateChannel.PLAY }
        play = { playStatus(UpdateAvailability.UPDATE_AVAILABLE, 3, installStatus = InstallStatus.DOWNLOADED) }
        val updates = updates()
        updates.check(manual = false)
        val downloaded = updates.state.value

        play = { throw IOException("offline") }
        updates.check(manual = true)

        assertEquals(downloaded, updates.state.value)
        assertEquals(UpdateState.Unavailable, updates.notice.value!!.outcome)
    }

    // ---- An APK installation updating itself ----

    @Test fun updatesItselfWithoutANoticeAndInstallsOnlyOnceNobodyUsesTheApp() = runTest {
        device.inFront = true
        device.connected = true
        val updates = updates(self = device)

        found(updates)

        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)
        assertNull("nothing interrupts anyone", updates.notice.value)
        assertEquals(1, device.downloads)
        assertTrue(device.committed.isEmpty())

        device.inFront = false
        updates.onAppStopped()
        assertEquals(listOf("install"), device.scheduled)
        assertFalse(updates.installWhenIdle())

        assertEquals(UpdateState.Installing(SELF_RELEASE), updates.state.value)
        assertEquals(listOf(1), device.committed)
        assertEquals("the connections were running at the commit", 3, prefs.getInt(AppUpdates.KEY_RESTORE_CONNECTION, 0))
    }

    @Test fun meteredNetworkWaitsForWifiUnlessThePersonAsks() = runTest {
        device.metered = true
        device.inFront = true
        val updates = updates(self = device)

        found(updates)

        assertEquals(UpdateState.Available(SELF_RELEASE), updates.state.value)
        assertEquals(0, device.downloads)
        assertEquals(listOf("download"), device.scheduled)
        assertNull(updates.notice.value)

        // Settings → Check for updates → Update downloads on any network and says when it is ready.
        updates.check(manual = true)
        assertEquals(ApkOffer.DOWNLOAD, updates.apkOffer(SELF_RELEASE, manual = true))
        updates.download()
        runCurrent()

        assertEquals(1, device.downloads)
        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)
        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.notice.value!!.outcome)
    }

    @Test fun wifiLostDuringAnAutomaticDownloadKeepsTheBytesAndWaits() = runTest {
        val updates = updates(self = device)
        device.arriving = CompletableDeferred()
        found(updates)
        assertEquals(UpdateState.Downloading(SELF_RELEASE, 0, SIZE, quiet = true), updates.state.value)

        device.metered = true
        device.progress(1_000)
        runCurrent()

        assertEquals(UpdateState.Available(SELF_RELEASE), updates.state.value)
        assertEquals(listOf("download"), device.scheduled)
    }

    @Test fun missingPermissionAsksOnceInsideTheNoticeAndContinuesWhenAllowed() = runTest {
        device.installAllowed = false
        device.inFront = true
        val updates = updates(self = device)

        found(updates)

        val notice = updates.notice.value!!
        assertEquals(UpdateState.Available(SELF_RELEASE), notice.outcome)
        assertFalse(notice.manual)
        assertEquals(ApkOffer.ALLOW, updates.apkOffer(SELF_RELEASE, manual = false))
        assertEquals("nothing is downloaded before the person allowed it", 0, device.downloads)

        // Allow: Android's settings open; back without the permission nothing more is asked that day.
        updates.onExternalUpdateStarted()
        updates.onForeground()
        runCurrent()
        assertNull(updates.notice.value)
        assertEquals(0, device.downloads)

        device.installAllowed = true
        updates.onForeground()
        runCurrent()
        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)
        assertNull(updates.notice.value)
    }

    @Test fun android11DownloadsThenAsksForTheRestartWithoutThePermissionQuestion() = runTest {
        device.installAllowed = false
        device.inFront = true
        val updates = updates(self = device, sdk = 30)

        found(updates)

        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)
        assertEquals(UpdateNotice(1, manual = false, outcome = UpdateState.Downloaded(SELF_RELEASE)), updates.notice.value)
        device.inFront = false
        updates.onAppStopped()
        assertFalse(updates.installWhenIdle())
        assertTrue("never by itself before Android 12", device.scheduled.isEmpty() && device.committed.isEmpty())

        device.inFront = true
        updates.restartToUpdate()
        runCurrent()
        assertEquals(listOf(1), device.committed)
    }

    @Test fun neverInstallsOverACallUnsentTextOrAnUpload() = runTest {
        val updates = updates(self = device)
        found(updates)

        for (blocker in UpdateBlocker.entries) {
            device.blocker = blocker
            assertTrue("in use: try again later", updates.installWhenIdle())
            assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)

            // Restart to update names what to finish and leaves the update downloaded.
            updates.restartToUpdate()
            assertEquals(blocker, updates.notice.value!!.blocker)
            assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)
        }
        assertTrue(device.committed.isEmpty())

        device.blocker = null
        updates.restartToUpdate()
        runCurrent()
        assertEquals(listOf(1), device.committed)
    }

    @Test fun someoneComingBackWhileTheInstallIsStagedCallsItOff() = runTest {
        val updates = updates(self = device)
        found(updates)
        device.staging = CompletableDeferred()

        val job = launch { updates.installWhenIdle() }
        runCurrent()
        device.inFront = true
        device.staging!!.complete(Unit)
        job.join()

        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)
        assertEquals(listOf(1), device.abandoned)
        assertTrue(device.committed.isEmpty())
    }

    @Test fun aFailedInstallIsRetriedOnceADayAndTheThirdFailureOffersTheBrowser() = runTest {
        val updates = updates(self = device)
        found(updates)

        repeat(2) { attempt ->
            assertFalse(updates.installWhenIdle())
            assertEquals(attempt + 1, device.committed.size)
            updates.onInstallResult(device.committed.last(), PackageInstaller.STATUS_FAILURE)
            assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)

            assertFalse(updates.installWhenIdle())
            assertEquals("not again within the day", attempt + 1, device.committed.size)
            clock += DAY
        }
        assertFalse(updates.installWhenIdle())
        updates.onInstallResult(device.committed.last(), PackageInstaller.STATUS_FAILURE)

        assertEquals(UpdateState.Available(SELF_RELEASE), updates.state.value)
        assertEquals(ApkOffer.BROWSER, updates.apkOffer(SELF_RELEASE, manual = false))
        assertTrue("the download is gone", device.files.isEmpty())
        clock += DAY
        found(updates)
        assertEquals(1, device.downloads)
        assertEquals("the browser download is offered like before", UpdateState.Available(SELF_RELEASE), updates.notice.value!!.outcome)
    }

    @Test fun aRejectedDownloadCountsAsAFailureAndWaitsADay() = runTest {
        val updates = updates(self = device)
        device.failure = ApkRejectedException("wrong digest")

        found(updates)
        assertEquals(UpdateState.Available(SELF_RELEASE), updates.state.value)
        assertEquals(1, prefs.getInt(AppUpdates.KEY_FAILURES, 0))

        updates.onForeground()
        runCurrent()
        assertEquals("held for a day", 1, device.downloads)
    }

    @Test fun androidAskingToConfirmInTheBackgroundLeavesTheUpdateForATap() = runTest {
        val updates = updates(self = device)
        found(updates)
        assertFalse(updates.installWhenIdle())

        assertFalse("not in front: the caller posts Update ready", updates.onInstallNeedsConfirmation())
        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)

        clock += DAY
        assertFalse(updates.installWhenIdle())
        assertEquals("no second silent attempt for this release", 1, device.committed.size)
        device.inFront = true
        updates.onForeground()
        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.notice.value!!.outcome)
    }

    @Test fun aNewProcessContinuesWithTheSavedReleaseWithoutANewCheck() = runTest {
        device.metered = true
        found(updates(self = device))
        assertEquals(1, apkCalls)

        device.metered = false
        val restarted = updates(self = device)
        assertEquals(UpdateState.Available(SELF_RELEASE), restarted.state.value)
        restarted.runInBackground()

        assertEquals("the day's check was already spent", 1, apkCalls)
        assertEquals(1, device.downloads)
        assertEquals(listOf(1), device.committed)

        // The update is in: the next version's process finds nothing left to bring in.
        val updated = AppUpdates(
            prefs = prefs, scope = backgroundScope, automaticChecks = true, installedVersionCode = 3, sdkInt = DEVICE_SDK,
            resolveChannel = { channel() }, playManager = lazy<AppUpdateManager> { throw AssertionError() },
            apkLookup = { apk() }, now = { clock }, self = device,
        )
        assertEquals(UpdateState.Idle, updated.state.value)
        assertTrue(device.files.isEmpty())
        assertFalse(prefs.contains(AppUpdates.KEY_FOUND_CODE))
    }

    @Test fun connectionRestoreIsAskedOnceAndOnlyForTheInstalledVersion() = runTest {
        prefs.edit().putInt(AppUpdates.KEY_RESTORE_CONNECTION, INSTALLED_CODE).apply()
        val updates = updates(self = device)

        assertTrue(updates.takeConnectionRestore())
        assertFalse(updates.takeConnectionRestore())

        prefs.edit().putInt(AppUpdates.KEY_RESTORE_CONNECTION, INSTALLED_CODE + 1).apply()
        assertFalse("an install that never finished restores nothing", updates.takeConnectionRestore())
    }

    @Test fun switchOffIsTodaysNoticeAndBrowserWithNothingInTheBackground() = runTest {
        val updates = updates(self = device)
        found(updates)
        assertEquals(UpdateState.Downloaded(SELF_RELEASE), updates.state.value)

        updates.setAutomatic(false)

        assertEquals(UpdateState.Available(SELF_RELEASE), updates.state.value)
        assertTrue(device.files.isEmpty())
        assertEquals("cancel", device.scheduled.last())
        assertEquals(ApkOffer.BROWSER, updates.apkOffer(SELF_RELEASE, manual = true))
        assertFalse(updates.runInBackground())
        clock += DAY
        found(updates)
        assertEquals(UpdateNotice(1, manual = false, outcome = UpdateState.Available(SELF_RELEASE)), updates.notice.value)
        assertEquals(1, device.downloads)
        assertTrue(device.committed.isEmpty())
    }

    @Test fun playBuildAndReleasesWithoutADigestKeepTheBrowserPath() = runTest {
        // The Play build has no self-updater at all.
        val play = updates()
        found(play)
        assertEquals(UpdateNotice(1, manual = false, outcome = UpdateState.Available(SELF_RELEASE)), play.notice.value)
        assertEquals(ApkOffer.BROWSER, play.apkOffer(SELF_RELEASE, manual = true))
        assertFalse(play.updatesItself)
        assertFalse(play.runInBackground())

        prefs.map.clear()
        val updates = updates(self = device)
        apk = { apkRelease(3) }
        updates.check(manual = false)
        runCurrent()
        val plain = AvailableRelease(3, "1.0.3", UpdateDestination.Apk(apkUrl(3)))
        assertEquals(UpdateNotice(1, manual = false, outcome = UpdateState.Available(plain)), updates.notice.value)
        assertEquals(ApkOffer.BROWSER, updates.apkOffer(plain, manual = true))
        assertEquals(0, device.downloads)
    }

    private class FakeSelfUpdater : SelfUpdater {
        override var metered = false
        override var installAllowed = true
        override var inFront = false
        override var connected = false
        var blocker: UpdateBlocker? = null
        val files = HashMap<Int, File>()
        var downloads = 0
        var failure: IOException? = null
        var arriving: CompletableDeferred<Unit>? = null
        var staging: CompletableDeferred<Unit>? = null
        var progress: (Long) -> Unit = {}
        val committed = ArrayList<Int>()
        val abandoned = ArrayList<Int>()
        val scheduled = ArrayList<String>()
        private var sessions = 0

        override fun blocker() = blocker
        override fun ready(versionCode: Int, file: ApkFile) = files[versionCode]
        override fun partial(versionCode: Int) = 0L
        override suspend fun download(url: String, versionCode: Int, file: ApkFile, progress: (Long) -> Unit): File {
            downloads++
            this.progress = progress
            arriving?.await()
            failure?.let { throw it }
            return File("$versionCode.apk").also { files[versionCode] = it }
        }
        override fun discard(keep: Int?) { files.keys.retainAll { it == keep } }
        override suspend fun stage(apk: File): Int {
            staging?.await()
            return ++sessions
        }
        override fun commit(session: Int) { committed += session }
        override fun abandon(session: Int) { abandoned += session }
        override fun scheduleDaily() { scheduled += "daily" }
        override fun scheduleDownload() { scheduled += "download" }
        override fun scheduleInstall() { scheduled += "install" }
        override fun cancelInstall() { scheduled += "cancelInstall" }
        override fun cancelJobs() { scheduled += "cancel" }
    }

    private companion object {
        const val SIZE = 83_000_000L
        val SELF_FILE = ApkFile(SIZE, "ab".repeat(32))
        val SELF_RELEASE = AvailableRelease(3, "1.0.3", UpdateDestination.Apk(apkUrl(3), SELF_FILE))

        fun selfRelease(code: Int) = ApkRelease(code, "1.0.$code", 26, apkUrl(code), SELF_FILE)

        const val INSTALLED_CODE = 2
        const val DEVICE_SDK = 34
        const val T0 = 1_800_000_000_000L
        const val HOUR = 60L * 60 * 1000
        const val DAY = 24 * HOUR

        fun apkUrl(code: Int) =
            "https://github.com/ircfiber/pages/releases/download/android-v1.0.$code/ircfiber-android.apk"

        fun apkRelease(code: Int, minSdk: Int = 26) = ApkRelease(code, "1.0.$code", minSdk, apkUrl(code))

        fun playStatus(
            availability: Int,
            availableCode: Int,
            installStatus: Int = InstallStatus.UNKNOWN,
            flexible: Boolean = true,
            bytes: Long = 0,
            total: Long = 0,
        ) = PlayUpdateStatus(availability, availableCode, installStatus, flexible, bytes, total)
    }
}
