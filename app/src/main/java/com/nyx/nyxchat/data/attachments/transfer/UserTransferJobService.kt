package com.nyx.nyxchat.data.attachments.transfer

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * The upload and the tapped downloads on API 34+ (`docs/protocols/attachments.md`, "On the device"): user-initiated data
 * transfer jobs, scheduled while the app is visible ([PlatformTransferScheduler]), with no extras.
 * The fixed id says the direction: [PlatformTransferScheduler.UPLOAD_JOB_ID] runs the upload phase
 * (grants, uploads and descriptors) under "Sending attachment", and
 * [PlatformTransferScheduler.DOWNLOAD_JOB_ID] the download phase (the items the user tapped) under
 * "Downloading attachment". Both can run at once on this service, each in a run of its own
 * ([JobRuns]): the platform stops one job by its id, and only that job's work stops.
 *
 * It never dials: a grant or a descriptor that finds no socket waits for the next connection or
 * foregrounding, and the job ends. A transient failure asks the platform for its back-off. The app
 * lock cancels it.
 *
 * Its fields are `dagger.Lazy`, so a start in a process with no session builds nothing that holds
 * a key: the job checks the session first and ends.
 *
 * Only API 34+ schedules it; the manifest declares it on every level.
 */
@AndroidEntryPoint
class UserTransferJobService : JobService() {

    @Inject
    lateinit var transferJob: dagger.Lazy<TransferJob>

    @Inject
    lateinit var notifications: dagger.Lazy<TransferNotifications>

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The run of each job this service holds, by its job id. */
    private val runs = JobRuns(scope)

    override fun onStartJob(params: JobParameters): Boolean {
        val download = params.jobId == PlatformTransferScheduler.DOWNLOAD_JOB_ID
        // A user-initiated job shows its notification within seconds of starting
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (download) {
                setNotification(params, TransferNotifications.DOWNLOAD_NOTIFICATION_ID, notifications.get().downloading(), JOB_END_NOTIFICATION_POLICY_REMOVE)
            } else {
                setNotification(params, TransferNotifications.TRANSFER_NOTIFICATION_ID, notifications.get().sending(), JOB_END_NOTIFICATION_POLICY_REMOVE)
            }
        }
        val phase = if (download) TransferPhase.DOWNLOAD else TransferPhase.UPLOAD
        runs.start(params.jobId) {
            val outcome = transferJob.get().run(setOf(phase)) { }
            jobFinished(params, outcome == TransferJobOutcome.RETRY)
        }
        return true
    }

    /**
     * Stopped by the platform (the network went, a quota, a replacing schedule) or cancelled by the
     * app lock: the run of this job's id stops, and the other direction's goes on. What is stored
     * resumes it.
     */
    override fun onStopJob(params: JobParameters): Boolean {
        runs.stop(params.jobId)
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * The runs of the jobs one [UserTransferJobService] holds, keyed by job id (`docs/protocols/attachments.md`, "On the device":
 * one fixed id per direction). Each run is its own [Job], so a stop of one id cancels that run only,
 * and a run that ended leaves the map by itself. Safe to use from any thread.
 */
internal class JobRuns(private val scope: CoroutineScope) {
    private val running = ConcurrentHashMap<Int, Job>()

    /**
     * Runs [work] as the work of job [jobId]. A run that id still had is cancelled first: the
     * platform starts an id again only once it stopped the run before.
     */
    fun start(jobId: Int, work: suspend CoroutineScope.() -> Unit) {
        val run = scope.launch(start = CoroutineStart.LAZY, block = work)
        running.put(jobId, run)?.cancel()
        run.invokeOnCompletion { running.remove(jobId, run) }
        run.start()
    }

    /** Cancels the run of job [jobId], and no other. */
    fun stop(jobId: Int) {
        running.remove(jobId)?.cancel()
    }

    /** Whether job [jobId] has a run that has not ended. */
    fun isRunning(jobId: Int): Boolean = running[jobId]?.isActive == true
}
