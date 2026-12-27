package com.kevinpostal.fiberirc.data.update

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.kevinpostal.fiberirc.data.media.MediaNetwork
import java.io.File
import okhttp3.OkHttpClient

/**
 * What an APK installation needs from the device to update itself; [AppUpdates] decides when to use it. Play builds
 * have none: they carry no install permission.
 */
internal interface SelfUpdater {
    /** The active network is metered (cellular, a hotspot) or missing. */
    val metered: Boolean

    /** The person allowed IRC Fiber to install apps (Android's "install unknown apps"). */
    val installAllowed: Boolean

    /** A screen of the app is showing. */
    val inFront: Boolean

    /** The IRC connections are running, kept by their foreground service. */
    val connected: Boolean

    /** What installing right now would cut off; null when nothing. */
    fun blocker(): UpdateBlocker?

    /** See [ApkDownloader]. */
    fun ready(versionCode: Int, file: ApkFile): File?
    fun partial(versionCode: Int): Long
    suspend fun download(url: String, versionCode: Int, file: ApkFile, progress: (Long) -> Unit): File
    fun discard(keep: Int?)

    /** See [ApkInstaller]. */
    suspend fun stage(apk: File): Int
    fun commit(session: Int)
    fun abandon(session: Int)

    /** See [UpdateJobs]. */
    fun scheduleDaily()
    fun scheduleDownload()
    fun scheduleInstall()
    fun cancelInstall()
    fun cancelJobs()
}

/** The real device: downloads under `cacheDir/updates`, Android's package installer and JobScheduler. */
internal class DeviceSelfUpdater(
    private val app: Context,
    client: OkHttpClient,
    private val blockerNow: () -> UpdateBlocker?,
    private val connectedNow: () -> Boolean,
) : SelfUpdater {
    private val downloader = ApkDownloader(client, File(app.cacheDir, "updates")) { apk ->
        app.packageManager.getPackageArchiveInfo(apk.path, 0)?.let {
            ApkIdentity(it.packageName, PackageInfoCompat.getLongVersionCode(it))
        }
    }
    private val installer = ApkInstaller(app)
    private val jobs = UpdateJobs(app)

    override val metered: Boolean get() = MediaNetwork.get(app).isMetered.value
    override val installAllowed: Boolean get() = installer.allowed
    override val inFront: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    override val connected: Boolean get() = connectedNow()

    override fun blocker(): UpdateBlocker? = blockerNow()

    override fun ready(versionCode: Int, file: ApkFile): File? = downloader.ready(versionCode, file)
    override fun partial(versionCode: Int): Long = downloader.partial(versionCode)
    override suspend fun download(url: String, versionCode: Int, file: ApkFile, progress: (Long) -> Unit): File =
        downloader.download(url, versionCode, file, progress)
    override fun discard(keep: Int?) = downloader.discard(keep)

    override suspend fun stage(apk: File): Int = installer.stage(apk)
    override fun commit(session: Int) = installer.commit(session)
    override fun abandon(session: Int) = installer.abandon(session)

    override fun scheduleDaily() = jobs.scheduleDaily()
    override fun scheduleDownload() = jobs.scheduleDownload()
    override fun scheduleInstall() = jobs.scheduleInstall()
    override fun cancelInstall() = jobs.cancelInstall()
    override fun cancelJobs() = jobs.cancelAll()
}

/**
 * Process-start wiring for self-updating: the daily job, and telling [updates] when the app leaves the screen (a
 * downloaded update installs five minutes later) and when it returns (it doesn't).
 */
fun startSelfUpdates(updates: AppUpdates) {
    updates.start()
    ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = updates.onAppStarted()
        override fun onStop(owner: LifecycleOwner) = updates.onAppStopped()
    })
}
