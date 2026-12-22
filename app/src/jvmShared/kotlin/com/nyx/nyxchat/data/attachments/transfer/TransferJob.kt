package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import javax.inject.Inject

/** What one run of a transfer job came to, and so what the job tells its platform. */
enum class TransferJobOutcome {
    /** No usable session: the job touched nothing and ends; the next PIN reschedules. */
    NO_SESSION,

    /** Nothing left: the job ends. */
    DONE,

    /** A transient failure: the platform runs the job again after its back-off. */
    RETRY,

    /** A grant or a descriptor waits for a socket: the job ends, and the next connection or foregrounding reschedules. */
    WAITING,

    /** The platform refused the foreground start: the job ends, and the next foregrounding reschedules. */
    FOREGROUND_REFUSED,

    /** The app lock or a cancel stopped it. */
    STOPPED,
}

/**
 * The body every transfer job shares (`docs/protocols/attachments.md`, "On the device"): [TransferWorker], [UserTransferJobService]
 * (an upload or a download) and [PrepareService].
 *
 * It checks `sessionUsable` first, before it builds anything that reaches storage: the runner,
 * the manager and the store are `dagger.Lazy`, so a job the system starts in a process with no session
 * builds none of them (but the runner, for a job with a preparation, to withdraw its announcement) and ends ([TransferJobOutcome.NO_SESSION]), and the next PIN reschedules what is left
 * ([TransferManager.rescheduleAfterPin]). Its notification goes up next, through [startForeground],
 * the seam where the platform can refuse a foreground start from the background (API 31–33,
 * `ForegroundServiceStartNotAllowedException`, an `IllegalStateException`): the job then checkpoints,
 * runs no pass, and the manager reschedules at the next foregrounding (a [PrepareService] withdraws its own announcement). Only then does the pass run.
 *
 * A pass that only prepared ([PrepareService]) hands what it prepared to the upload when it ends
 * ([TransferManager.afterPreparation]), unless the session ended or the pass was stopped.
 */
class TransferJob @Inject constructor(
    private val session: SessionUsableCheck,
    private val runner: Lazy<TransferRunner>,
    private val manager: Lazy<TransferManager>,
    private val store: Lazy<TransferStore>,
) {
    /**
     * Runs the [phases] of the queue. [startForeground] puts the job's notification up for the
     * first phase before the pass, and again whenever the pass moves to another phase.
     */
    suspend fun run(phases: Set<TransferPhase>, startForeground: suspend (TransferPhase) -> Unit): TransferJobOutcome {
        if (!session.checkSessionUsable()) {
            withdrawPreparation(phases)
            return TransferJobOutcome.NO_SESSION
        }

        val first = TransferPhase.entries.first { it in phases }
        try {
            startForeground(first)
        } catch (e: IllegalStateException) {
            // The type only: a throwable passed to Logger skips its sanitiser
            Logger.w(TAG, "Transfer job refused a foreground start: ${e.javaClass.simpleName}")
            manager.get().rescheduleLater()
            return TransferJobOutcome.FOREGROUND_REFUSED
        }

        var shown = first
        val result = try {
            runner.get().run(phases) { phase ->
                if (phase != shown) {
                    shown = phase
                    startForeground(phase)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A bug or a storage failure; the next run starts from what is stored
            Logger.e(TAG, "Transfer pass failed: ${e.javaClass.simpleName}")
            TransferPassResult.Retry(0)
        }
        val prepared = phases == setOf(TransferPhase.PREPARE) && result != TransferPassResult.NoSession && result != TransferPassResult.Stopped
        if (prepared) handOverUpload()
        if (TransferPhase.UPLOAD in phases && (result == TransferPassResult.Done || result is TransferPassResult.Retry)) rearmUpload(result)
        return when (result) {
            TransferPassResult.NoSession -> TransferJobOutcome.NO_SESSION
            TransferPassResult.Done -> TransferJobOutcome.DONE
            is TransferPassResult.Retry -> TransferJobOutcome.RETRY
            TransferPassResult.Stopped -> TransferJobOutcome.STOPPED
            TransferPassResult.WaitForConnection -> {
                manager.get().rescheduleLater()
                TransferJobOutcome.WAITING
            }
        }
    }

    /**
     * An upload pass ended Done or Retry with an item still uploadable: nothing else re-arms it, so
     * the next authenticated connection or foregrounding reschedules it. Without this the item sat
     * until a new send, after a pass that failed early and a platform back-off that ended in seconds.
     * A Retry arms the events only ([TransferManager.rescheduleOnNextEvent]): the platform's back-off
     * stays the delay between such passes. A descriptor that a Done pass left unsent waits for its
     * recipient's session, a payment token or the socket, and whichever comes sends it: another pass
     * would only find the same.
     */
    private suspend fun rearmUpload(result: TransferPassResult) {
        // A lock between the pass and here already stopped the transfers: arming now would outlive `stopForLock`
        if (!session.checkSessionUsable()) return
        val uploadable = try {
            val work = store.get().unfinished()
            work?.uploadable == true && (result is TransferPassResult.Retry || work.itemsLeft)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only; the item stays stored and the next send or PIN asks again
            Logger.e(TAG, "Upload left-over not read after the pass: ${e.javaClass.simpleName}")
            return
        }
        Logger.d(TAG, "Upload pass ended: $result, uploadable left: $uploadable")
        if (!uploadable) return
        // A Retry is run again by the platform after its back-off; the watchdog would cut that short
        if (result is TransferPassResult.Retry) manager.get().rescheduleOnNextEvent() else manager.get().rescheduleLater()
    }

    /**
     * A job with a preparation phase that ends for want of a session: the preparation the manager announced
     * ([TransferRunner.expectPreparation]) will not run, and an upload pass would wait up to ten
     * minutes for it.
     */
    private fun withdrawPreparation(phases: Set<TransferPhase>) {
        if (TransferPhase.PREPARE in phases) runner.get().preparationNotStarted()
    }

    /** What the preparation left goes to the upload; a failure to hand it over is logged, and the next PIN or send asks again. */
    private suspend fun handOverUpload() {
        try {
            manager.get().afterPreparation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only
            Logger.e(TAG, "Upload not handed over after the preparation: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "TransferJob"
    }
}

/** The wait before a preparation pass that ended wanting another try runs again. */
const val PREPARE_RERUN_DELAY_MILLIS = 2_000L

/**
 * Runs [pass], and again after [rerunDelayMillis] while it ends wanting another try
 * ([TransferJobOutcome.RETRY]), up to [TransferRunner.MAX_STALLED_PASSES] passes in all, the
 * number of passes in a row that move nothing before the runner fails the message. Returns
 * the outcome of the last pass.
 */
suspend fun runPreparePasses(rerunDelayMillis: Long = PREPARE_RERUN_DELAY_MILLIS, pass: suspend () -> TransferJobOutcome): TransferJobOutcome {
    var outcome = pass()
    var passes = 1
    while (outcome == TransferJobOutcome.RETRY && passes < TransferRunner.MAX_STALLED_PASSES) {
        delay(rerunDelayMillis)
        outcome = pass()
        passes++
    }
    return outcome
}
