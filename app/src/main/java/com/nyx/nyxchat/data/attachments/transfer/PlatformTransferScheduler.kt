package com.nyx.nyxchat.data.attachments.transfer

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TransferScheduler] on the platform's job APIs. Jobs carry no identifiers: WorkManager keeps
 * its work in its own plaintext SQLite and JobScheduler keeps extras in system storage, so there is
 * one fixed user-initiated job id per direction ([UPLOAD_JOB_ID], [DOWNLOAD_JOB_ID]), one fixed
 * unique work name ([UNIQUE_WORK_NAME]), no input data, no tag of our own (WorkManager adds the
 * worker's class name to every request) and no extras; each pass reads its queue from SQLCipher.
 *
 * The preparation is [PrepareService] on every level, started while the app is visible. It needs no network and runs beside
 * the upload: a source that was picked is read at once, offline or behind a long upload, while its read grant lasts.
 *
 * - **API 34+.** The upload,
 *   and the download of what the user tapped, are each a user-initiated data transfer job at
 *   maximum priority, needing any network, with the bytes it moves as its estimate. Scheduling it fails outside visibility; that is
 *   [ScheduleResult.NOT_ALLOWED], and the next foregrounding schedules it. A job already pending or
 *   running under the id is replaced, so it is scheduled only when the manager asks for the upload,
 *   which it does only when no upload pass runs.
 * - **API 26–33.** One expedited `CoroutineWorker` that uploads and downloads, falling
 *   back to ordinary work out of quota,
 *   needing a connected network, with an exponential back-off. A request replaces the one enqueued
 *   under the name ([ExistingWorkPolicy.REPLACE]): the manager asks only when no pass runs in this
 *   process, so what it replaces is in no pass, most often waiting out a back-off after a transient
 *   failure, and a send the user just made runs now rather than behind that back-off. Nothing is
 *   lost, since every pass reads its queue from SQLCipher. WorkManager's own JobScheduler ids stay in
 *   [WORK_MANAGER_JOB_ID_MIN]..[WORK_MANAGER_JOB_ID_MAX], clear of the fixed ids.
 *
 * The note to self needs no network, so its pass is asked for apart from any upload ([scheduleLocal]):
 * on API 34+ [PrepareService], which needs none; on API 26–33 an expedited [LocalTransferWorker]
 * under [LOCAL_UNIQUE_WORK_NAME], with no network constraint, that only prepares and keeps.
 *
 * Cancelling on API 34+ leaves WorkManager alone: it is never started there just to cancel nothing.
 */
@Singleton
class PlatformTransferScheduler internal constructor(
    private val context: Context,
    private val sdkInt: Int,
    private val enqueueWork: (String, ExistingWorkPolicy, OneTimeWorkRequest) -> Unit,
    private val cancelWork: (String) -> Unit,
    private val startPreparation: () -> Boolean,
    private val stopPreparation: () -> Unit,
) : TransferScheduler {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        sdkInt = Build.VERSION.SDK_INT,
        enqueueWork = { name, policy, request -> WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request) },
        cancelWork = { name -> WorkManager.getInstance(context).cancelUniqueWork(name) },
        startPreparation = { PrepareService.start(context) },
        stopPreparation = { PrepareService.stop(context) },
    )

    /** Whether this device runs the API 34+ jobs: [PrepareService] and a user-initiated upload. */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private val usesUserInitiatedJobs: Boolean
        get() = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun schedule(prepare: Boolean, upload: Boolean, estimatedUploadBytes: Long): ScheduleResult {
        if (!usesUserInitiatedJobs) {
            val preparing = !prepare || startPreparation()
            // The work may be enqueued from the background, where the preparation is refused: what is ready still goes
            if (upload) enqueueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, transferWork())
            return if (preparing) ScheduleResult.SCHEDULED else ScheduleResult.NOT_ALLOWED
        }
        if (prepare && !startPreparation()) return ScheduleResult.NOT_ALLOWED
        return if (upload) scheduleUpload(estimatedUploadBytes) else ScheduleResult.SCHEDULED
    }

    override fun scheduleLocal(): ScheduleResult {
        if (!usesUserInitiatedJobs) {
            enqueueWork(LOCAL_UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, localTransferWork())
            return ScheduleResult.SCHEDULED
        }
        return if (startPreparation()) ScheduleResult.SCHEDULED else ScheduleResult.NOT_ALLOWED
    }

    override fun scheduleDownload(estimatedDownloadBytes: Long): ScheduleResult {
        if (!usesUserInitiatedJobs) {
            // The one job downloads too
            enqueueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, transferWork())
            return ScheduleResult.SCHEDULED
        }
        return scheduleUserInitiated(downloadJob(estimatedDownloadBytes))
    }

    override fun cancelAll() {
        if (!usesUserInitiatedJobs) {
            cancelWork(UNIQUE_WORK_NAME)
            cancelWork(LOCAL_UNIQUE_WORK_NAME)
            stopPreparation()
            return
        }
        jobScheduler()?.let { scheduler ->
            scheduler.cancel(UPLOAD_JOB_ID)
            scheduler.cancel(DOWNLOAD_JOB_ID)
        }
        stopPreparation()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduleUpload(estimatedUploadBytes: Long): ScheduleResult = scheduleUserInitiated(uploadJob(estimatedUploadBytes))

    /** Schedules [job], a user-initiated job; the platform refuses one outside visibility. */
    private fun scheduleUserInitiated(job: JobInfo): ScheduleResult {
        val scheduler = jobScheduler() ?: return ScheduleResult.NOT_ALLOWED
        val scheduled = try {
            scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
        } catch (e: RuntimeException) {
            // Outside visibility a user-initiated job is refused; the type only
            Logger.w(TAG, "Transfer job not scheduled: ${e.javaClass.simpleName}")
            false
        }
        return if (scheduled) ScheduleResult.SCHEDULED else ScheduleResult.NOT_ALLOWED
    }

    private fun jobScheduler(): JobScheduler? = context.getSystemService(JobScheduler::class.java)

    /** The upload job of API 34+: the fixed id, no extras. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    internal fun uploadJob(estimatedUploadBytes: Long): JobInfo = JobInfo.Builder(UPLOAD_JOB_ID, ComponentName(context, UserTransferJobService::class.java))
        .setUserInitiated(true)
        .setPriority(JobInfo.PRIORITY_MAX)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setEstimatedNetworkBytes(UNKNOWN_BYTES, estimatedUploadBytes.takeIf { it > 0 } ?: UNKNOWN_BYTES)
        .build()

    /** The download job of API 34+: the fixed id, no extras. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    internal fun downloadJob(estimatedDownloadBytes: Long): JobInfo = JobInfo.Builder(DOWNLOAD_JOB_ID, ComponentName(context, UserTransferJobService::class.java))
        .setUserInitiated(true)
        .setPriority(JobInfo.PRIORITY_MAX)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setEstimatedNetworkBytes(estimatedDownloadBytes.takeIf { it > 0 } ?: UNKNOWN_BYTES, UNKNOWN_BYTES)
        .build()

    /** The work of API 26–33: no input data, no tag of our own. */
    internal fun transferWork(): OneTimeWorkRequest = OneTimeWorkRequest.Builder(TransferWorker::class.java)
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACK_OFF_SECONDS, TimeUnit.SECONDS)
        .build()

    /** The note-to-self work of API 26–33: as [transferWork], with no network constraint. */
    internal fun localTransferWork(): OneTimeWorkRequest = OneTimeWorkRequest.Builder(LocalTransferWorker::class.java)
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACK_OFF_SECONDS, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val TAG = "TransferScheduler"

        /** The one user-initiated job id of each direction; WorkManager's ids stay outside them. */
        const val UPLOAD_JOB_ID = 7_301
        const val DOWNLOAD_JOB_ID = 7_302

        /** The one unique work name of the API 26–33 job. */
        const val UNIQUE_WORK_NAME = "transfers"

        /** The one unique work name of the API 26–33 note-to-self job. */
        const val LOCAL_UNIQUE_WORK_NAME = "local-transfers"

        /** The JobScheduler ids WorkManager may use ([androidx.work.Configuration.Builder.setJobSchedulerJobIdRange]). */
        const val WORK_MANAGER_JOB_ID_MIN = 10_000
        const val WORK_MANAGER_JOB_ID_MAX = 19_999

        /** [JobInfo.NETWORK_BYTES_UNKNOWN], as the `Long` the estimate takes. */
        private const val UNKNOWN_BYTES = JobInfo.NETWORK_BYTES_UNKNOWN.toLong()

        /** The first back-off of the API 26–33 job after a transient failure. */
        private const val BACK_OFF_SECONDS = 30L
    }
}
