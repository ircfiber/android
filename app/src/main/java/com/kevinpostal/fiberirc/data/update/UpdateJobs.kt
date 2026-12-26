package com.kevinpostal.fiberirc.data.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.kevinpostal.fiberirc.FiberIrcApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The background work of self-updating, on the platform's JobScheduler:
 * - [DAILY]: once a day on an unmetered network with the battery not low, surviving a reboot
 *   (`RECEIVE_BOOT_COMPLETED`). Checks, downloads and, when the app isn't in use, installs.
 * - [DOWNLOAD]: the same pass as soon as an unmetered network is there, for a release found on a metered one.
 * - [INSTALL]: about five minutes after the app left the screen with a downloaded update; in use at that moment, it
 *   tries again later.
 */
internal class UpdateJobs(private val app: Context) {
    private val scheduler get() = app.getSystemService(JobScheduler::class.java)

    private fun job(id: Int) = JobInfo.Builder(id, ComponentName(app, UpdateJobService::class.java))

    /** Left alone when already scheduled: scheduling again would restart its day. */
    fun scheduleDaily() {
        if (scheduler.getPendingJob(DAILY) != null) return
        scheduler.schedule(
            job(DAILY)
                .setPeriodic(DAY_MILLIS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build(),
        )
    }

    fun scheduleDownload() {
        if (scheduler.getPendingJob(DOWNLOAD) != null) return
        scheduler.schedule(
            job(DOWNLOAD)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setBackoffCriteria(RETRY_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build(),
        )
    }

    fun scheduleInstall() {
        scheduler.schedule(
            job(INSTALL)
                .setMinimumLatency(INSTALL_DELAY_MILLIS)
                .setBackoffCriteria(RETRY_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build(),
        )
    }

    fun cancelInstall() = scheduler.cancel(INSTALL)

    fun cancelAll() {
        scheduler.cancel(DAILY)
        scheduler.cancel(DOWNLOAD)
        scheduler.cancel(INSTALL)
    }

    companion object {
        const val DAILY = 0x1F1B01
        const val DOWNLOAD = 0x1F1B02
        const val INSTALL = 0x1F1B03
        private const val DAY_MILLIS = 24L * 60 * 60 * 1000
        private const val INSTALL_DELAY_MILLIS = 5L * 60 * 1000
        private const val RETRY_MILLIS = 15L * 60 * 1000
    }
}

/** Runs [UpdateJobs]' jobs on the main thread, where [AppUpdates] lives. */
class UpdateJobService : JobService() {
    private val scope = MainScope()
    private val running = HashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val updates = (application as FiberIrcApp).deps.appUpdates
        running[params.jobId] = scope.launch {
            val again = if (params.jobId == UpdateJobs.INSTALL) updates.installWhenIdle() else updates.runInBackground()
            running.remove(params.jobId)
            jobFinished(params, again)
        }
        return true
    }

    /** Android took the job's conditions away (the network, its time). A download keeps its bytes for the next run. */
    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return params.jobId != UpdateJobs.DAILY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
