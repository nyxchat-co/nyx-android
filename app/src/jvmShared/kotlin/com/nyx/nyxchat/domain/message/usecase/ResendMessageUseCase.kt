package com.nyx.nyxchat.domain.message.usecase

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.model.WhistleOpenResend
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Re-sends one message that is sitting in [MessageStatus.FAILED], or a group message that reached
 * somebody and still owes a copy to a member whose copy failed.
 *
 * The message keeps its id, content and timestamp and travels the same envelope and fan-out path
 * as the original attempt — only its status moves `FAILED -> SENDING -> SENT | FAILED`, or on to
 * `DELIVERED` when the recipient's receipt reaches the row before the send path settles it.
 *
 * A receipt can also settle the `FAILED` row itself, in a direct or whistle conversation, while
 * the user is about to retry it: the attempt was marked failed after its frame had left, and the
 * recipient's receipt moves it `FAILED -> DELIVERED` ([MessageRepository.markDelivered]). A receipt
 * that lands before the pre-read below leaves the row no longer `FAILED`, so the resend returns a
 * failure and sends nothing. One that lands between the pre-read and the repository's claim wins
 * that claim, and the message comes back `DELIVERED` without going on the wire, which counts as
 * success.
 *
 * A message queued in a whistle whose open was never delivered ([WhistleRepository.resendOpen])
 * is resent by sending the open again: it comes back `SENDING` ([Outcome.IN_TRANSFER]), waiting for
 * the organisation's accept, which sends it. An open that is not confirmed again fails the resend
 * with [WhistleOpenNotSentException]. Only the user's request sends it: the outbox sweep leaves
 * these messages alone ([awaitsWhistleOpen]).
 *
 * A group message that is `SENT` or `DELIVERED` with failed recipients who are still members
 * (`docs/protocols/groups.md`, "Reliability") goes again to those recipients only, under the same id, and keeps its
 * status ([MessageRepository.resendToFailedRecipients]). The outbox lists such messages beside the
 * `FAILED` ones.
 *
 * Every request is honoured: the budget that stops the app replaying a dead message forever
 * belongs to [RetryFailedMessagesUseCase], because it governs the automatic sweep. A user tapping
 * retry has made a fresh decision, and a retry button that quietly does nothing is worse than one
 * that fails again.
 *
 * ## Why this is a singleton
 * Two callers can aim at the same message at once: the user tapping retry, and the sweep that
 * runs when the socket comes back. Serializing every resend behind one lock means the loser of
 * that race finds the message already `SENT` and no-ops, instead of putting a second copy on the
 * wire.
 */
@Singleton
class ResendMessageUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val whistleRepository: WhistleRepository,
) {

    companion object {
        private const val TAG = "CHAT_MESSAGE_FLOW"
    }

    /** Where a resend that did not fail left the message. */
    enum class Outcome {
        /** `SENT`, or `DELIVERED` when the receipt beat the settle or the claim. */
        SENT,

        /**
         * Still `SENDING`: an attachment message with an item to prepare or upload, handed to a
         * transfer job (`docs/protocols/attachments.md`, "On the device"). It is not sent yet, and the job can still
         * fail it.
         * Also a whistle message back in the queue for the accept, after its open was sent again.
         */
        IN_TRANSFER,
    }

    /**
     * The failure of a resend whose whistle open the mediator did not confirm. The row stays
     * `FAILED` through the wait for the answer, so the chat has no other sign that the tap counted.
     */
    class WhistleOpenNotSentException : IOException("The whistle could not be opened")

    /** Serializes every resend, whoever asked for it. */
    private val sendLock = Mutex()

    /**
     * Re-send the failed message [messageId].
     *
     * @return success once the message reaches `SENT` (or `DELIVERED`, when the receipt beat the
     * settle or the claim), as [Outcome.SENT], otherwise a failure describing why it did not — a
     * text is never left in `SENDING`. An attachment message with an item still to prepare or
     * upload comes back `SENDING`, handed to a transfer job, as [Outcome.IN_TRANSFER]. One whose
     * blob is past its replay window is replaced by a new message (`docs/protocols/attachments.md`, "Lifetimes"); the
     * outcome is that new message's, and a second resend of the old one fails as gone. A message
     * that is no longer `FAILED` when this starts, including one a receipt has already moved to
     * `DELIVERED`, is a failure that sends nothing, unless it is a group message with failed
     * recipients: success once every one of them took its copy, a failure while one is still owed.
     *
     * The user's Retry: the message goes without the time it was written, and the receiver files it
     * when it arrives, where it is seen. The outbox sends with [replay].
     */
    suspend operator fun invoke(messageId: String): Result<Outcome> = retry(messageId, byUser = true)

    /** The outbox's replay of [messageId], settled as [invoke] settles: it carries the time the message was written. */
    suspend fun replay(messageId: String): Result<Outcome> = retry(messageId, byUser = false)

    private suspend fun retry(messageId: String, byUser: Boolean): Result<Outcome> = try {
        sendLock.withLock { resend(messageId, byUser) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Message ids are local UUIDs, so the id itself would be safe to log — the content and
        // the recipient are what must never reach here.
        Logger.w(TAG, "Resend failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    /**
     * Whether [conversationId] is a pending whistle whose open the mediator has not confirmed. Its
     * `FAILED` messages are not for the outbox sweep: sending them would send the open again on
     * every sweep, past the bound on its sends. Only the source's resend does ([invoke]). A read
     * that fails says no.
     */
    suspend fun awaitsWhistleOpen(conversationId: String): Boolean = try {
        whistleRepository.isOpenUnconfirmed(conversationId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Could not read the state of a whistle open: ${e.javaClass.simpleName}")
        false
    }

    private suspend fun resend(messageId: String, byUser: Boolean): Result<Outcome> {
        if (messageId.isBlank()) {
            return Result.failure(IllegalArgumentException("Message id is required"))
        }

        val existing = messageRepository.getMessage(messageId)
            ?: return Result.failure(NoSuchElementException("Message no longer exists"))

        if (existing.status != MessageStatus.FAILED) {
            // A group message that reached somebody goes again to the members it did not reach;
            // anything else, someone got there first — most often the sweep and a user tap
            // landing together.
            return when (messageRepository.resendToFailedRecipients(messageId, byUser)) {
                true -> Result.success(Outcome.SENT)
                false -> Result.failure(IOException("Message could not be delivered to every recipient"))
                null -> Result.failure(IllegalStateException("Message is not awaiting a retry"))
            }
        }

        // A message of a whistle whose open was not delivered goes with the open: nothing else may
        // be sent to the opener DID, so the open is sent again and the message waits for the accept
        // as it did.
        when (whistleRepository.resendOpen(existing.conversationId)) {
            WhistleOpenResend.SENT -> return Result.success(Outcome.IN_TRANSFER)
            WhistleOpenResend.NOT_SENT -> return Result.failure(WhistleOpenNotSentException())
            WhistleOpenResend.NOT_AN_OPEN -> Unit
        }

        val settled = messageRepository.resendMessage(messageId, byUser)
            ?: return Result.failure(NoSuchElementException("Message no longer exists"))
        return outcomeOf(settled)
    }

    /**
     * Sends a message written offline that is still `SENDING` ([MessageRepository.heldOfflineMessages]),
     * from that status: it never reads `FAILED` on the way. Settles as [invoke] does.
     */
    suspend fun resendHeld(messageId: String): Result<Outcome> = try {
        sendLock.withLock {
            val settled = messageRepository.resendHeld(messageId)
            if (settled == null) Result.failure(NoSuchElementException("Message no longer exists")) else outcomeOf(settled)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Resend of a held message failed: ${e.javaClass.simpleName}")
        Result.failure(e)
    }

    private fun outcomeOf(settled: Message): Result<Outcome> = when (settled.status) {
        MessageStatus.FAILED -> Result.failure(IOException("Message could not be delivered"))
        MessageStatus.SENDING -> Result.success(Outcome.IN_TRANSFER)
        else -> Result.success(Outcome.SENT)
    }
}
