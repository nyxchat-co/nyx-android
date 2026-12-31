package com.nyx.nyxchat.domain.share.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsParams
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsParams
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.chat.ourDidIn
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * @property content the share as the picker shows it
 * @property text the text that goes with it, as the user left the field
 * @property targetConversationIds the chats it goes to
 */
data class ShareToChatsParams(
    val content: SharedContent,
    val text: String,
    val targetConversationIds: List<String>,
) {
    // The text and the ids are the user's own words and chats
    override fun toString(): String = "ShareToChatsParams(content=$content, targets=${targetConversationIds.size})"
}

/**
 * How a share went to several chats, as a forward's result.
 *
 * @property targets the chats it is being sent to
 * @property refusedTargets the picked chats that no longer take it
 */
data class ShareToChatsResult(
    val targets: List<String>,
    val refusedTargets: List<String>,
) {
    override fun toString(): String = "ShareToChatsResult(targets=${targets.size}, refused=${refusedTargets.size})"
}

/**
 * Sends a share to several chats without opening one (`docs/protocols/attachments.md`, "On the device"). Each chat gets
 * one message of its own, as its composer would have made it: the items with the text as their caption, or the text alone.
 * The messages of all the chats are stored in one step before the first is sent ([SendAttachmentsUseCase.toSeveral],
 * [MessageRepository.storeForSending]), so a closed or locked app loses none of them, and each item is read and
 * prepared once while every chat gets a file and a key of its own. The chats and their number are those a forward takes
 * ([ForwardRules]); no link preview is fetched. At Maximum the chats take turns a gap apart, as a forward's do
 * ([ChatSpacing.inTurn]); below it they are sent at once.
 *
 * Everything is checked before anything is sent, and a refusal is an [AppError.ValidationError] whose `field` says what was
 * refused; so is a failure to read, or to store the messages, and after any of them the share still waits in
 * [PendingShareStore]. It is taken from there only when the sends start, so it is sent once. They run in the
 * application scope, so they finish whatever becomes of the picker: a message that fails after it was stored stays in
 * its chat to be sent again.
 *
 * @return the chats it goes to, or null when the share no longer waits (it was sent, replaced or dropped): nothing was
 *   sent then
 */
class ShareToChatsUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val groupRepository: GroupRepository,
    private val classifyPicked: ClassifyPickedAttachmentsUseCase,
    private val sendAttachments: SendAttachmentsUseCase,
    private val pendingShare: PendingShareStore,
    @ApplicationScope private val scope: CoroutineScope,
    private val spacing: ChatSpacing,
) : UseCase<ShareToChatsParams, ShareToChatsResult?> {

    companion object {
        private const val TAG = "ShareToChats"

        /** `field` of a refusal over the chats: none that takes the share, or more than [ForwardRules.MAX_TARGETS]. */
        const val FIELD_TARGETS = "targets"

        /** `field` of a refusal over the text: over the caption's or the chat's limit. */
        const val FIELD_TEXT = "text"

        /** `field` of a refusal over an item that cannot be sent, or a share with nothing left in it. */
        const val FIELD_ITEMS = "items"

        /** `field` of a refusal over an item over the largest size. */
        const val FIELD_TOO_LARGE = "tooLarge"

        /** `field` of a refusal over a video that is too long. */
        const val FIELD_TOO_LONG = "tooLong"
    }

    override suspend operator fun invoke(params: ShareToChatsParams): ShareToChatsResult? {
        val targetIds = params.targetConversationIds.distinct()
        if (targetIds.size !in 1..ForwardRules.MAX_TARGETS) refuse(FIELD_TARGETS)
        val targets = targetIds.mapNotNull { id ->
            val conversation = messageRepository.getConversationById(id)?.takeIf(ForwardRules::acceptsForward) ?: return@mapNotNull null
            groupRepository.ourDidIn(conversation)?.let { conversation.id to it }
        }
        if (targets.isEmpty()) refuse(FIELD_TARGETS)

        val items = itemsOf(params.content)
        val text = MessageText.withoutNul(params.text).trim()
        if (items.isEmpty() && !MessageText.hasText(text)) refuse(FIELD_ITEMS)
        if (MessageText.isOverChatBudget(text) || (items.isNotEmpty() && text.length > AppConstants.Validation.MAX_MESSAGE_LENGTH)) refuse(FIELD_TEXT)

        val sentTo = targets.map { it.first }
        // Nothing suspends between taking the share and starting its sends, so no lock or cancel can lose it
        if (!pendingShare.take(params.content)) return null
        // In the application scope and awaited: the caller hears whether every chat's message was stored, and leaving changes nothing
        scope.async {
            try {
                if (items.isEmpty()) {
                    sendText(targets, text)
                } else {
                    val caption = text.takeIf { MessageText.hasText(it) }
                    sendAttachments.toSeveral(targets.map { (conversationId, ourDid) -> SendAttachmentsParams(conversationId, ourDid, caption, items) })
                }
            } catch (e: Exception) {
                // Nothing was stored: the share waits again
                pendingShare.putBack(params.content)
                throw e
            }
        }.await()
        return ShareToChatsResult(sentTo, targetIds - sentTo.toSet())
    }

    /** What the composer of one chat would hold for [content]; all of it, or a refusal. */
    private suspend fun itemsOf(content: SharedContent): List<OutgoingAttachment> {
        val picks = listOf(content.media to true, content.documents to false)
            .filter { (uris, _) -> uris.isNotEmpty() }
            .map { (uris, fromPhotoPicker) -> classifyPicked(ClassifyPickedAttachmentsParams(uris, fromPhotoPicker)) }
        if (picks.any { it.tooLarge.isNotEmpty() }) refuse(FIELD_TOO_LARGE)
        if (picks.any { it.tooLong.isNotEmpty() }) refuse(FIELD_TOO_LONG)
        val items = picks.flatMap { classified -> classified.items.map { it.item } }
        if (items.size < content.media.size + content.documents.size) refuse(FIELD_ITEMS)
        return items
    }

    /**
     * Stores [text] as a message of every chat of [targets], then sends them: below Maximum each on its own, so a chat that
     * waits holds up no other, and at Maximum in turns.
     */
    private suspend fun sendText(targets: List<Pair<String, String>>, text: String) {
        val stored = messageRepository.storeForSending(targets.map { (conversationId, ourDid) -> Message.createTextMessage(conversationId, ourDid, text) })
        scope.launch {
            if (spacing.isMaximum) {
                spacing.inTurn(stored, { it.senderId }) { send(it.id) }
            } else {
                stored.forEach { launch { send(it.id) } }
            }
        }
    }

    private suspend fun send(messageId: String) {
        try {
            messageRepository.sendStored(messageId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser. The row stays, to be sent again.
            Logger.w(TAG, "A share was not sent: ${e.javaClass.simpleName}")
        }
    }

    private fun refuse(field: String): Nothing = throw AppError.ValidationError("The share cannot be sent", field = field)
}
