package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.conversation.DeleteReach
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import com.nyx.nyxchat.domain.model.Result as DomainResult

/**
 * Deletes a conversation and its local history.
 *
 * No protocol message goes to the other participants of a chat unless the delete is for everyone
 * ([invoke]'s `forEveryone`), so they keep their copy of it. An ACTIVE group we are in is left first (`docs/protocols/groups.md`, "Leaving and removal"), with the same leave the chat
 * offers: its members are told through the leave outbox, which outlives the delete, so the group
 * stops sending to us instead of sending to a DID nothing reads. A group that cannot be left stays
 * as it is, history included. A CLOSED group is deleted as any other conversation. The repository
 * tells the mediator, on a connection that lists `push/1`, that our DID in the conversation wakes
 * nothing any more.
 *
 * The leave of a group we are the admin of passes the group on ("Handing the group over"): to the `successor` the person chose,
 * or, where nobody was asked, as with several chats at once, to the member who has been in it the longest of those who can.
 *
 * A chat not set up on this linked device ([ChatSetups]) is deleted here alone, a group included: nothing sent from it would arrive.
 *
 * ## For everyone
 * Offered where [DeleteReach.offeredFor] says so, and a request, never a promise:
 * - an ACTIVE direct chat queues one `chat-delete` for its peer in the delete's own transaction,
 *   and the control outbox sends it from the application scope;
 * - an ACTIVE group is left with `"erase": true`, which asks the members to delete our messages;
 * - a PENDING or ACTIVE whistle first asks its organisation to erase the thread, synchronously.
 *   When the organisation cannot be reached nothing is deleted, here or there, and the result is
 *   [Result.Unreachable]: the person is asked again, or deletes on this phone only.
 *
 * Our own blobs of the conversation are asked to be dropped on the mediator in each case.
 */
class DeleteConversationUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
    private val whistleRepository: WhistleRepository,
    private val messageDeletion: MessageDeletionRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
    private val setups: dagger.Lazy<ChatSetups> = dagger.Lazy { ChatSetups { flowOf(null) } },
) {
    /**
     * Outcome of the delete. [Error.errorType] names the failure for the log: the failure's type
     * (`BlankConversationId` for a blank id, `LeaveGroupFailed` for a leave that failed without
     * one), never its text, which can quote ids or DIDs. The UI renders its own localized copy.
     */
    sealed class Result {
        data object Success : Result()

        data class Error(val errorType: String) : Result()

        /** Deleted here, and the other side ([name]: the contact, group or organisation) was asked to erase its copy. */
        data class Asked(val name: String) : Result()

        /** A delete for everyone of a whistle that its organisation could not be asked about: nothing was deleted. */
        data object Unreachable : Result()

        /** A linked device, a group the account administers: only the main device leaves it, so nothing was sent or deleted. */
        data object AdminOnMainDevice : Result()
    }

    /** A delete of an act on several chats, stored: [send] has what it still has to tell leave, at the chat's turn, and says what came of it. */
    class Stored(val send: suspend () -> Result)

    /**
     * The local half of a delete in an act on several chats, with what it has to tell stored behind it, so that an app that
     * closes before the chat's turn loses none of it. Nothing is written to a mailbox here, and none is dialled. A whistle,
     * whose organisation answers first, and a group with changes of ours still queued, which its leave would drop, are
     * deleted whole at their turn.
     */
    suspend fun store(conversationId: String, forEveryone: Boolean = false): Stored {
        val whole = try {
            val type = messageRepository.getConversationById(conversationId)?.type
            type == null || type == ConversationType.WHISTLE || (type == ConversationType.GROUP && messageDeletion.hasQueuedControls(conversationId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            true
        }
        if (whole) return Stored { invoke(conversationId, forEveryone) }

        val later = ArrayList<suspend () -> Unit>()
        val result = withContext(MailboxReach(null)) { delete(conversationId, forEveryone, successor = null, later) }
        return Stored {
            for (send in later) send()
            result
        }
    }

    suspend operator fun invoke(conversationId: String, forEveryone: Boolean = false, successor: String? = null): Result = delete(conversationId, forEveryone, successor, later = null)

    /** The delete. What leaves for it goes now, or is added to [later] when it is given. */
    private suspend fun delete(conversationId: String, forEveryone: Boolean, successor: String?, later: MutableList<suspend () -> Unit>?): Result {
        if (conversationId.isBlank()) {
            return Result.Error(BLANK_CONVERSATION_ID)
        }

        return try {
            // A chat not set up on this linked device reaches nobody from here: its copy goes, and no leave is queued
            if (setups.get().observe(conversationId).first() != null) {
                messageRepository.deleteConversation(conversationId)
                return Result.Success
            }
            val conversation = messageRepository.getConversationById(conversationId)
            if (forEveryone && conversation != null && DeleteReach.offeredFor(conversation)) {
                return deleteForEveryone(conversation, successor, later)
            }
            if (isActiveGroupOfOurs(conversationId)) {
                flushBeforeLeaving(conversationId)
                val left = groupRepository.leaveGroup(conversationId, successor = successor ?: longestStandingSuccessor(conversationId))
                // A leave that failed may still have committed before its delivery failed; only a
                // group we are still in keeps its history
                if (left.isFailure && isActiveGroupOfOurs(conversationId)) {
                    return notLeft(left.exceptionOrNull())
                }
                later?.add { sendLeave(conversationId) }
            }
            messageRepository.deleteConversation(conversationId)
            Result.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(e.javaClass.simpleName)
        }
    }

    /** What a delete comes to when the leave it starts with failed, and we are still in the group. */
    private fun notLeft(cause: Throwable?): Result = when (cause) {
        is GroupFailure.AdminOnMainDevice -> Result.AdminOnMainDevice
        else -> Result.Error(cause?.javaClass?.simpleName ?: LEAVE_GROUP_FAILED)
    }

    /** The leave a delete stored, and what our other devices are told of it. */
    private suspend fun sendLeave(groupId: String) {
        groupRepository.sendOwedLeave(groupId)
        sync.get().actSent(groupId)
    }

    private suspend fun deleteForEveryone(conversation: Conversation, successor: String?, later: MutableList<suspend () -> Unit>?): Result {
        val id = conversation.id
        val name = conversation.displayName
        // Read before the rows go: the blobs of our own messages
        val leftovers = messageDeletion.leftoversOf(id)
        when (conversation.type) {
            ConversationType.WHISTLE -> {
                if (whistleRepository.eraseAtOrganisation(id) is DomainResult.Error) return Result.Unreachable
                // The organisation took the request: leaving the screen now must not leave the thread half here.
                // The blobs go on the whistle's own lane, which the delete ends, so they go first
                withContext(NonCancellable) {
                    messageDeletion.clearLeftovers(id, leftovers)
                    messageRepository.deleteConversation(id)
                }
            }
            ConversationType.GROUP -> {
                if (isActiveGroupOfOurs(id)) {
                    flushBeforeLeaving(id)
                    val left = groupRepository.leaveGroup(id, eraseMine = true, successor = successor ?: longestStandingSuccessor(id))
                    if (left.isFailure && isActiveGroupOfOurs(id)) return notLeft(left.exceptionOrNull())
                }
                messageRepository.deleteConversation(id)
                // The person does not wait on the mediator for the blobs
                val blobs = { scope.launch { messageDeletion.clearLeftovers(id, leftovers) } }
                if (later == null) {
                    blobs()
                } else {
                    later.add {
                        sendLeave(id)
                        blobs()
                    }
                }
            }
            else -> {
                val ourDid = conversation.participants.firstOrNull { it.isCurrentUser }?.userId
                sync.get().chatDeleting(id)
                messageRepository.deleteConversation(id, forEveryone = true)
                // Leaving the screen right after the tap must not cancel the send or the blob deletes, so they start before
                // our other devices are told, which the screen waits for
                val tell = {
                    scope.launch { messageDeletion.clearLeftovers(id, leftovers) }
                    scope.launch { flush(ourDid?.let { FlushCause.ChatDeleted(it) }) }
                }
                if (later == null) tell()
                sync.get().chatDeleted(id)
                later?.add {
                    tell()
                    sync.get().actSent(id)
                }
            }
        }
        return Result.Asked(name)
    }

    /** The one who takes [groupId] over where nobody was asked, or null where we hand nothing on or nobody can. */
    private suspend fun longestStandingSuccessor(groupId: String): String? = groupRepository.observeGroupAdmin(groupId).first()
        .takeIf { it.isUs && it.onMainDevice }
        ?.successors
        ?.firstOrNull()

    /** What the person did in the group and is still queued goes first, on its own link: the leave drops it. */
    private suspend fun flushBeforeLeaving(conversationId: String) {
        withTimeoutOrNull(FLUSH_TIMEOUT_MS) { flush(FlushCause.Chat(conversationId)) }
    }

    /** An ACTIVE group conversation we hold our own member record for. */
    private suspend fun isActiveGroupOfOurs(conversationId: String): Boolean {
        val conversation = messageRepository.getConversationById(conversationId) ?: return false
        return conversation.type == ConversationType.GROUP &&
            conversation.status == ConversationStatus.ACTIVE &&
            groupRepository.getOurGroupDid(conversationId) != null
    }

    private companion object {
        const val BLANK_CONVERSATION_ID = "BlankConversationId"
        const val LEAVE_GROUP_FAILED = "LeaveGroupFailed"

        /** How long a leave waits for the control outbox to go out. */
        const val FLUSH_TIMEOUT_MS = 5_000L
    }
}
