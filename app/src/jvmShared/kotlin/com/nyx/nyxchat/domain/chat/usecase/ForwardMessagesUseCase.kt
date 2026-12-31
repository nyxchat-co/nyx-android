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
 * The sending runs in the application scope, one coroutine for each chat, the chat's messages in
 * order: a chat that is offline does not hold up the others, and leaving the screen does not stop
 * a forward the user confirmed. At Maximum each chat starts a gap after the one before it ([ChatSpacing]). A message that fails in one chat does not stop the rest; it stays
 * there as a failed message the user can resend.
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
        scope.launch {
            sends.forEachIndexed { index, (target, ourDid) ->
                if (index > 0) spacing.next()
                launch { forwardInto(target, ourDid, messages, comment) }
            }
        }
        return ForwardResult(targets = targets.size, refusedTargets = targetIds.size - targets.size)
    }

    /** Sends [messages] and then [comment] into [target], in order; a message that fails is logged, by its type only, and the rest go on. */
    private suspend fun forwardInto(target: Conversation, ourDid: String, messages: List<Message>, comment: String) {
        for (message in messages) {
            try {
                if (message.type == MessageType.TEXT) {
                    sendMessage(SendMessageParams(conversationId = target.id, content = message.content, senderId = ourDid))
                } else if (!forwardAttachment(target, ourDid, message)) {
                    Logger.w(TAG, "An item was gone before it could be forwarded")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "A message was not forwarded: ${e.javaClass.simpleName}")
            }
        }
        if (comment.isEmpty()) return
        try {
            sendMessage(SendMessageParams(conversationId = target.id, content = comment, senderId = ourDid))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A comment was not sent: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Makes [message] again in [target] under a new id, with its items encrypted afresh, and hands
     * it to the transfer layer. The rows and the hand-over finish together, whatever becomes of the
     * caller.
     *
     * @return false when an item could not be copied
     */
    private suspend fun forwardAttachment(target: Conversation, ourDid: String, message: Message): Boolean {
        val draft = Message(
            id = UUID.randomUUID().toString(),
            conversationId = target.id,
            senderId = ourDid,
            content = message.content,
            timestamp = System.currentTimeMillis(),
            status = MessageStatus.SENDING,
            type = message.type,
        )
        withContext(NonCancellable) {
            forwardAttachments.createForward(draft, message.id)?.also { transfers.enqueueSend(it.id) }
        } ?: return false
        if (!target.isNoteToSelf) {
            requestFirstTransferPermission()
        }
        Logger.d(TAG, "Forwarded an attachment message")
        return true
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
