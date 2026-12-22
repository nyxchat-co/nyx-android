package com.nyx.nyxchat.data.attachments.transfer

/** Whether the platform took a transfer job (`docs/protocols/attachments.md`, "On the device"). */
enum class ScheduleResult {
    SCHEDULED,

    /** Refused because the app is not visible: the next foregrounding schedules it. */
    NOT_ALLOWED,
}

/**
 * Starts the transfer jobs (`docs/protocols/attachments.md`, "On the device"): on API 34+ the preparation under [PrepareService],
 * and the upload and the tapped downloads as user-initiated data transfer jobs
 * ([UserTransferJobService]); on API 26–33 one expedited WorkManager job ([TransferWorker]) that
 * does all three.
 */
interface TransferScheduler {
    /**
     * Starts the work left: the preparation when [prepare], and the upload of about
     * [estimatedUploadBytes] when [upload]. The manager asks for each only when no pass of it runs
     * in this process.
     */
    fun schedule(prepare: Boolean, upload: Boolean, estimatedUploadBytes: Long): ScheduleResult

    /**
     * Starts the pass that prepares and keeps the note to self, which uploads nothing and so needs
     * no network. The manager asks only when no preparation pass runs in this process.
     */
    fun scheduleLocal(): ScheduleResult

    /**
     * Starts the download of what the user tapped, about [estimatedDownloadBytes]. The manager asks
     * only when no download pass runs in this process.
     */
    fun scheduleDownload(estimatedDownloadBytes: Long): ScheduleResult

    /** Cancels every transfer job and stops the preparation. */
    fun cancelAll()
}
