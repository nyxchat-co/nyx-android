package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.attachment.repository.ForwardAttachmentRepository
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a forward is asked to do.
 *
 * @property sourceConversationId the chat the messages are in
 * @property messageIds the messages, in any order; they go in the order they were sent
 * @property targetConversationIds the chats they go to
 * @property comment a text of the user's that follows the forwarded messages in each chat, or null for none
 */
data class ForwardParams(
    val sourceConversationId: String,
    val messageIds: List<String>,
    val targetConversationIds: List<String>,
    val comment: String?,
) {
    // The ids and the comment are the user's own words and chats
    override fun toString(): String = "ForwardParams(messages=${messageIds.size}, targets=${targetConversationIds.size})"
}

/**
 * What a forward set going.
 *
 * @property targets the chats the messages are being sent to
 * @property refusedTargets the chats left out because they take no forward: a whistle thread, a
 *   closed or pending chat, or one that is gone
 */
data class ForwardResult(val targets: Int, val refusedTargets: Int)

/**
 * Forwards messages to other chats: each message goes to each chat as a new message of ours,
 * under a new id, with no mark of where it came from and no reference to it.
 *
 * - **Text** is sent as a text ([SendMessageUseCase]); the target chat's lifetime applies to it as
 *   to any message sent there.
 * - **Attachment messages** are made again: each item is encrypted under a new key from this
 *   device's own copy of it and uploaded as a new blob, and the source's blob and key are never
 *   used ([ForwardAttachmentRepository], `docs/protocols/attachments.md`, "Lifetimes"). The caption goes with them.
 * - **The comment** follows the forwarded messages in each chat.
 *
 * Everything is checked before anything is sent, and a refusal is an [AppError.ValidationError]
 * whose `field` says what was refused ([FIELD_MESSAGES], [FIELD_ITEMS], [FIELD_TARGETS],
 * [FIELD_SOURCE] or [FIELD_COMMENT]): no message at all, more than [ForwardRules.MAX_MESSAGES], one that is deleted,
 * view-once, a system line or an attachment message whose items are not on this device; no
 * target or more than [ForwardRules.MAX_TARGETS], or none that takes a forward; a source that is
 * a whistle thread (never forwarded from, since the thread is the organisation's record); a comment
 * over the chat budget. A target that takes no forward (a whistle thread among them) is left out
 * and counted in [ForwardResult.refusedTargets].
 *
 * The work runs in the application scope, so leaving the screen does not stop a forward the user
 * confirmed. Every message and attachment copy is stored for every chat first, as on its way, and
 * only then sent: an app that closes part way through sends the rest later. Below Maximum the chats
 * send at once, one coroutine for each, the chat's messages in order, so a chat that is offline does
 * not hold up the others. At Maximum they take turns a gap apart ([ChatSpacing.inTurn]). A message
 * that fails in one chat does not stop the rest; it stays there as a failed message the user can
 * resend.
 */
@Singleton
class ForwardMessagesUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
    private val sendMessage: SendMessageUseCase,
    private val forwardAttachments: ForwardAttachmentRepository,
    private val transfers: AttachmentTransferRepository,
    private val requestNotificationPermission: RequestNotificationPermissionUseCase,
    @ApplicationScope private val scope: CoroutineScope,
    private val spacing: ChatSpacing,
) : UseCase<ForwardParams, ForwardResult> {

    companion object {
        private const val TAG = "ForwardMessages"

        /** `field` of a refusal over the messages. */
        const val FIELD_MESSAGES = "messages"

        /** `field` of a refusal over an attachment that is not on this device. */
        const val FIELD_ITEMS = "items"

        /** `field` of a refusal over the chats they go to. */
        const val FIELD_TARGETS = "targets"

        /** `field` of a refusal over the chat they come from. */
        const val FIELD_SOURCE = "source"

        /** `field` of a refusal over the comment. */
        const val FIELD_COMMENT = "comment"
    }

    override suspend operator fun invoke(params: ForwardParams): ForwardResult {
        val ids = params.messageIds.distinct()
        if (ids.size !in 1..ForwardRules.MAX_MESSAGES) throw AppError.ValidationError("A forward carries 1 to ${ForwardRules.MAX_MESSAGES} messages", field = FIELD_MESSAGES)
        val targetIds = params.targetConversationIds.distinct()
        if (targetIds.size !in 1..ForwardRules.MAX_TARGETS) throw AppError.ValidationError("A forward goes to 1 to ${ForwardRules.MAX_TARGETS} chats", field = FIELD_TARGETS)
        val comment = params.comment?.let(MessageText::withoutNul)?.trim().orEmpty()
        if (MessageText.isOverChatBudget(comment)) throw AppError.ValidationError("Comment is too long", field = FIELD_COMMENT)

        val source = messageRepository.getConversationById(params.sourceConversationId)
        if (source == null || !ForwardRules.canForwardFrom(source)) throw AppError.ValidationError("Messages of this chat are not forwarded", field = FIELD_SOURCE)
        val messages = ids.map { id ->
            val message = messageRepository.getMessage(id)
            if (message == null || message.conversationId != source.id || !ForwardRules.canForward(message)) {
                throw AppError.ValidationError("A message cannot be forwarded", field = FIELD_MESSAGES)
            }
            if (message.type != MessageType.TEXT && !forwardAttachments.isForwardable(id)) {
                throw AppError.ValidationError("An item of the message is not on this device", field = FIELD_ITEMS)
            }
            message
        }.sortedBy { it.timestamp }

        val targets = targetIds.mapNotNull { id -> messageRepository.getConversationById(id)?.takeIf(ForwardRules::acceptsForward) }
        if (targets.isEmpty()) throw AppError.ValidationError("None of the chats takes a forward", field = FIELD_TARGETS)

        val sends = targets.mapNotNull { target -> ourDidIn(target)?.let { target to it } }
        scope.launch { storeThenSend(sends, messages, comment) }
        return ForwardResult(targets = targets.size, refusedTargets = targetIds.size - targets.size)
    }

    /** What one chat is to get: its target, our DID in it and what was stored for it, in the order to send. */
    private class Chat(val target: Conversation, val ourDid: String, val stored: List<Stored>)

    private class Stored(val messageId: String, val isAttachment: Boolean)

    private suspend fun storeThenSend(sends: List<Pair<Conversation, String>>, messages: List<Message>, comment: String) {
        val chats = ArrayList<Chat>()
        try {
            for ((target, ourDid) in sends) chats += Chat(target, ourDid, storeFor(target, ourDid, messages, comment))
            if (spacing.isMaximum) {
                spacing.inTurn(chats, { it.ourDid }, turn = ::send)
            } else {
                coroutineScope { chats.forEach { chat -> launch { send(chat) } } }
            }
        } finally {
            // A turn that did not come leaves its copies to the next transfer job
            chats.forEach { chat -> chat.stored.filter { it.isAttachment }.forEach { transfers.releaseSend(it.messageId) } }
        }
    }

    /** Stores [messages] and then [comment] for [target]; one that fails is logged, by its type only, and the rest go on. */
    private suspend fun storeFor(target: Conversation, ourDid: String, messages: List<Message>, comment: String): List<Stored> {
        val stored = ArrayList<Stored>()
        for (message in messages) {
            attempt("A message was not forwarded") {
                if (message.type == MessageType.TEXT) {
                    stored += Stored(sendMessage.store(SendMessageParams(conversationId = target.id, content = message.content, senderId = ourDid)).id, isAttachment = false)
                } else {
                    val copy = copyAttachment(target, ourDid, message)
                    if (copy == null) Logger.w(TAG, "An item was gone before it could be forwarded") else stored += Stored(copy, isAttachment = true)
                }
            }
        }
        if (comment.isNotEmpty()) {
            attempt("A comment was not sent") {
                stored += Stored(sendMessage.store(SendMessageParams(conversationId = target.id, content = comment, senderId = ourDid)).id, isAttachment = false)
            }
        }
        return stored
    }

    /** Sends what [storeFor] stored for one chat, in order. */
    private suspend fun send(chat: Chat) {
        for (stored in chat.stored) {
            attempt("A message was not forwarded") {
                if (!stored.isAttachment) return@attempt sendMessage.send(stored.messageId)
                withContext(NonCancellable) { transfers.enqueueSend(stored.messageId) }
                if (!chat.target.isNoteToSelf) requestFirstTransferPermission()
                Logger.d(TAG, "Forwarded an attachment message")
            }
        }
    }

    private suspend fun attempt(failure: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "$failure: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Makes [message] again in [target] under a new id, with its items encrypted afresh, held back
     * from the transfer layer until the chat's turn.
     *
     * @return the new message's id, or null when an item could not be copied
     */
    private suspend fun copyAttachment(target: Conversation, ourDid: String, message: Message): String? {
        val draft = Message(
            id = UUID.randomUUID().toString(),
            conversationId = target.id,
            senderId = ourDid,
            content = message.content,
            timestamp = System.currentTimeMillis(),
            status = MessageStatus.SENDING,
            type = message.type,
        )
        transfers.holdSend(draft.id)
        return withContext(NonCancellable) { forwardAttachments.createForward(draft, message.id)?.id }
    }

    /** The shared flow's first-transfer request; it never stops the forward. */
    private suspend fun requestFirstTransferPermission() {
        try {
            requestNotificationPermission(RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.FIRST_TRANSFER))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Notification permission not requested: ${e.javaClass.simpleName}")
        }
    }

    /** Our DID in [conversation]: the one the user is the participant under, or the group DID; null when it has none. */
    private suspend fun ourDidIn(conversation: Conversation): String? = when (conversation.type) {
        ConversationType.GROUP -> groupRepository.getOurGroupDid(conversation.id)
        else -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
    }
}
