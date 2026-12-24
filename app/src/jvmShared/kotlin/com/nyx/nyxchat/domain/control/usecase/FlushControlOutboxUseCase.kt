package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.domain.devices.UnlinkRetry
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends the control frames the outbox owes: after an authenticated connection has held, when a
 * ratchet session arrives (a frame that found none waits for it), and right after the user changes
 * a chat's timer. A failure is logged and ends the pass; the rows stay owed and the next trigger
 * tries again.
 */
@Singleton
class FlushControlOutboxUseCase @Inject constructor(
    private val repository: ControlOutboxRepository,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
    private val unlinks: dagger.Lazy<UnlinkRetry> = dagger.Lazy { UnlinkRetry.None },
) {

    /** A user frame went out: what the sync outbox owes may leave behind it, where that links no chats ([SentSync.userFrame]). */
    suspend operator fun invoke(): ControlFlushSummary = flushWith { sync.get().userFrame() }

    /** The connection held: every owed sync item may leave now, and a removed device is told again to leave. */
    suspend fun atConnect(): ControlFlushSummary = flushWith {
        sync.get().flush()
        unlinks.get().run()
    }

    /** A ratchet session arrived: an inbound event, so the control frames go and no sync item does. */
    suspend fun sessionReady(): ControlFlushSummary = flushWith { }

    /** The link of the mailbox [did] came up: what its chat [conversationId] owes goes on that link, and no sync item does. */
    suspend fun fromMailbox(conversationId: String, did: String): ControlFlushSummary = guarded { repository.flushMailbox(conversationId, did) }

    private suspend fun flushWith(syncStep: suspend () -> Unit): ControlFlushSummary = guarded { repository.flush().also { syncStep() } }

    private suspend fun guarded(pass: suspend () -> ControlFlushSummary): ControlFlushSummary = try {
        pass()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
        Logger.e(TAG, "Control outbox flush failed: ${e.javaClass.simpleName}")
        ControlFlushSummary(sent = 0, dropped = 0, owed = 0)
    }

    private companion object {
        const val TAG = "CONTROL_OUTBOX"
    }
}
