package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.data.attachments.export.ExportSweeper
import com.nyx.nyxchat.data.attachments.media.VoiceDrafts
import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.data.attachments.transfer.DownloadConditions
import com.nyx.nyxchat.data.attachments.transfer.DownloadNetwork
import com.nyx.nyxchat.data.attachments.transfer.ScheduleResult
import com.nyx.nyxchat.data.attachments.transfer.TransferJob
import com.nyx.nyxchat.data.attachments.transfer.TransferJobOutcome
import com.nyx.nyxchat.data.attachments.transfer.TransferManager
import com.nyx.nyxchat.data.attachments.transfer.TransferPhase
import com.nyx.nyxchat.data.attachments.transfer.TransferScheduler
import com.nyx.nyxchat.data.attachments.transfer.runPreparePasses
import com.nyx.nyxchat.desktop.network.DesktopNetwork
import com.nyx.nyxchat.desktop.shell.BackgroundWork
import com.nyx.nyxchat.desktop.shell.WindowFocus
import com.nyx.nyxchat.desktop.shell.WorkOutcome
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TransferScheduler] on [BackgroundWork]: the process is the only place a transfer can run, so each pass is a named
 * one-shot of the in-process runner, one name per direction as the phone has one job id per direction. A name asked
 * again replaces the pass under it, and a pass that ends wanting another try is run again after the runner's back-off.
 */
@Singleton
class DesktopTransferScheduler @Inject constructor(
    private val work: BackgroundWork,
    private val job: Lazy<TransferJob>,
    private val manager: Lazy<TransferManager>,
) : TransferScheduler {
    override fun schedule(prepare: Boolean, upload: Boolean, estimatedUploadBytes: Long): ScheduleResult {
        if (prepare) prepare()
        if (upload) pass(UPLOAD, TransferPhase.UPLOAD)
        return ScheduleResult.SCHEDULED
    }

    override fun scheduleLocal(): ScheduleResult {
        prepare()
        return ScheduleResult.SCHEDULED
    }

    override fun scheduleDownload(estimatedDownloadBytes: Long): ScheduleResult {
        pass(DOWNLOAD, TransferPhase.DOWNLOAD)
        return ScheduleResult.SCHEDULED
    }

    override fun cancelAll() {
        listOf(PREPARE, UPLOAD, DOWNLOAD).forEach(work::cancel)
    }

    /** The passes of the preparation end at once; one that still wants a try after the stall limit waits for the next event. */
    private fun prepare() {
        work.runOnce(PREPARE, 0) {
            if (runPreparePasses { job.get().run(setOf(TransferPhase.PREPARE)) { } } == TransferJobOutcome.RETRY) manager.get().rescheduleLater()
            WorkOutcome.DONE
        }
    }

    private fun pass(name: String, phase: TransferPhase) {
        work.runOnce(name, 0) {
            if (job.get().run(setOf(phase)) { } == TransferJobOutcome.RETRY) WorkOutcome.RETRY else WorkOutcome.DONE
        }
    }

    private companion object {
        const val PREPARE = "transfer-prepare"
        const val UPLOAD = "transfer-upload"
        const val DOWNLOAD = "transfer-download"
    }
}

/** Automatic downloads wait for the window to have the focus and for a network; the desktop cannot tell a metered one. */
@Singleton
class DesktopDownloadConditions @Inject constructor(
    focus: WindowFocus,
    machine: DesktopNetwork,
    @ApplicationScope scope: CoroutineScope,
) : DownloadConditions {
    override val foreground: StateFlow<Boolean> = focus.changes

    override val network: StateFlow<DownloadNetwork> = machine.online
        .map { online -> if (online) DownloadNetwork.UNMETERED else DownloadNetwork.NONE }
        .stateIn(scope, SharingStarted.Eagerly, if (machine.online.value) DownloadNetwork.UNMETERED else DownloadNetwork.NONE)
}

/** Nothing here hands a decrypted copy to another app: "Save as" writes where the user chose. */
@Singleton
class NoExports @Inject constructor() : ExportSweeper {
    override suspend fun empty() = Unit
}

/** The lock stops every transfer pass, drops the voice drafts and the open recording, and empties `tmp/`. */
@Singleton
class DesktopTransferLockCleanup @Inject constructor(
    private val manager: Lazy<TransferManager>,
    private val voiceDrafts: Lazy<VoiceDrafts>,
    private val voiceRecorder: Lazy<VoiceRecorder>,
) : AppLockCleanup {
    override suspend fun onLocked() {
        val transfers = manager.get()
        transfers.stopForLock()
        voiceDrafts.get().discardAll()
        try {
            voiceRecorder.get().discard()
        } finally {
            transfers.cleanUpAfterLock()
        }
    }
}
