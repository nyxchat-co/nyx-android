package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentRefusal
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.OutgoingNames
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.attachment.model.messageType
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.attachment.repository.OutgoingAttachmentRepository
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.chat.ScheduleRules
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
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
 * Parameters for sending attachments.
 *
 * @property conversationId the conversation the message goes into
 * @property senderId our DID in that conversation
 * @property caption the text that goes with the items, or null for none
 * @property items what the user picked, in the order the message shows them; empty for a voice note
 * @property voiceNote a recorded voice note the composer holds, sent alone, or null
 * @property viewOnce send the one image or video as view-once: the other side opens it once and it
 *   is then deleted on both devices (`docs/protocols/attachments.md`). It takes no caption.
 * @property scheduledAt when the message is to be sent, epoch millis, or null to send it now. A
 *   scheduled message is stored `SCHEDULED` and its items are prepared and encrypted, but nothing is
 *   uploaded or sent until the time has come ([FIELD_TIME], [FIELD_CONVERSATION] refuse a time in the
 *   past and a chat that takes no scheduled message).
 */
data class SendAttachmentsParams(
    val conversationId: String,
    val senderId: String,
    val caption: String?,
    val items: List<OutgoingAttachment>,
    val voiceNote: VoiceNoteDraft? = null,
    val viewOnce: Boolean = false,
    val scheduledAt: Long? = null,
)

/**
 * Sends an attachment message (`docs/protocols/attachments.md`, "On the device" step 1): the message row (`SENDING`, the
 * caption in `content`) and one `PREPARING` row per item, with its source, in one transaction, so
 * the bubble appears at once; then the message goes to the transfer layer, which prepares and
 * uploads the items and sends the descriptor once every item is uploaded.
 *
 * The rows and the hand-over run [NonCancellable]: a chat closed in between would otherwise leave a
 * `SENDING` message no transfer is coming for. Once handed over, the message no longer depends on
 * the caller's scope.
 *
 * A voice note ([SendAttachmentsParams.voiceNote]) goes alone, as one item: it was encrypted when
 * its recording stopped, so its item is stored `ENCRYPTED`, with its waveform, and
 * the transfer layer only uploads it. The draft is the message's from then on.
 *
 * This build sends plain files ([AttachmentKind.FILE]), photos ([AttachmentKind.IMAGE], re-encoded
 * when they are prepared), videos ([AttachmentKind.VIDEO], picked or recorded by the in-app camera,
 * transcoded when they are prepared) and voice notes.
 *
 * Each refusal is an [AppError.ValidationError] whose `field` names what was refused ([FIELD_ITEMS],
 * [FIELD_CAPTION], [FIELD_CONVERSATION] or [FIELD_VOICE_NOTE]), so the composer can say why in the
 * user's language without reading the message.
 *
 * **View once** ([SendAttachmentsParams.viewOnce]) is for exactly one photo or video, with no caption, in
 * a direct or group chat: a whistle thread, the note to self, a file, a voice note and a message with
 * more items or a caption are refused with [FIELD_ITEMS].
 *
 * **Whistle threads** take what the thread's record says its organisation takes
 * ([WhistleAttachmentsRepository]), and only once the thread is active. A message is refused with
 * the [AttachmentRefusal] of the first rule it breaks, before anything is stored: no
 * `attachments/1` on record, a photo sent as a file, an item of a kind the thread does not
 * receive, and an item whose padded size is over the thread's `max_bytes` where it is known before
 * preparation (a file whose provider names its size, a voice note). A photo's size is held to `max_bytes`
 * once it is prepared, before its upload. A file there carries `document.<ext>` rather than its
 * picked name unless the user kept the name ([OutgoingNames.GENERIC]).
 *
 * **The note-to-self conversation** takes every kind, with no peer behind it: the rows are the same
 * and the items are prepared on this device. On an account of one device the transfer layer then keeps
 * them as they are, the message `SENT` and the items `AVAILABLE`, instead of uploading them
 * ([com.nyx.nyxchat.data.attachments.transfer.TransferStore.keepLocal]): no blob is requested, no
 * grant is made and no descriptor is built. With another device on the account the items are uploaded
 * as a chat's are and the descriptor goes to that device through `sync`, to nobody else. Nothing asks
 * for the notification permission there.
 *
 * **A scheduled message** ([SendAttachmentsParams.scheduledAt]) is stored `SCHEDULED` with its time
 * in the same transaction, its items `PREPARING` as for any message, and handed to the transfer
 * layer, which prepares and encrypts them and goes no further: no grant is asked for, no byte is
 * uploaded and no descriptor is built before the send at its time moves the row to `SENDING`
 * ([com.nyx.nyxchat.domain.message.schedule.SendDueScheduledMessagesUseCase]), so nothing reaches
 * the mediator or the blob store early. The notification permission's first-transfer request waits for that send too.
 *
 * A message the transfer layer took also asks for the notification permission's first-transfer
 * request (`docs/protocols/push.md`, "Registration"), which does nothing on an install that asked before.
 */
@Singleton
class SendAttachmentsUseCase @Inject constructor(
    private val messageRepository: MessageRepository,
    private val outgoingAttachments: OutgoingAttachmentRepository,
    private val whistleAttachments: WhistleAttachmentsRepository,
    private val transfers: AttachmentTransferRepository,
    private val requestNotificationPermission: RequestNotificationPermissionUseCase,
    private val spacing: ChatSpacing,
    @ApplicationScope private val scope: CoroutineScope,
) : UseCase<SendAttachmentsParams, Message> {

    companion object {
        private const val TAG = "SendAttachments"

        /** Items per descriptor. */
        const val MAX_ITEMS = 10

        /** The kinds this build prepares from a picked or recorded source; a voice note comes as [SendAttachmentsParams.voiceNote]. */
        val SENDABLE_KINDS = setOf(AttachmentKind.FILE, AttachmentKind.IMAGE, AttachmentKind.VIDEO)

        /** `field` of a refusal over the items: none, more than [MAX_ITEMS], or a kind this build does not send. */
        const val FIELD_ITEMS = "items"

        /** `field` of a refusal over the caption: over its character limit or the chat byte budget. */
        const val FIELD_CAPTION = "caption"

        /** `field` of a refusal over the conversation: not found, a whistle thread, or closed. */
        const val FIELD_CONVERSATION = "conversation"

        /** `field` of a refusal over a voice note: sent with other items, or gone. */
        const val FIELD_VOICE_NOTE = "voiceNote"

        /** `field` of a refusal over the time a message is scheduled for: not in the future. */
        const val FIELD_TIME = "time"
    }

    /**
     * @return the message as stored, `SENDING`
     * @throws AppError.ValidationError for no item or more than ten, a kind this build does not
     *   send, a voice note with other items, a voice note that is gone, a caption over its limit,
     *   a conversation that takes no attachment, or what a whistle thread refuses, with its
     *   [AttachmentRefusal] ([AttachmentRefusal.of]), or a view-once message that is not one photo
     *   or video without a caption in a direct or group chat, or a time that is not in the future, or a
     *   chat that takes no scheduled message ([ScheduleRules.takes]); nothing is stored then, and a
     *   voice note stays the composer's
     */
    override suspend operator fun invoke(params: SendAttachmentsParams): Message {
        val checked = checked(params)
        val voiceNote = params.voiceNote
        val whistle = checked.conversation.type == ConversationType.WHISTLE

        // The rows and the hand-over finish together, whatever becomes of the caller
        val stored = withContext(NonCancellable) {
            val names = if (whistle) OutgoingNames.GENERIC else OutgoingNames.PICKED
            val created = if (voiceNote != null) outgoingAttachments.createVoiceMessage(checked.message, voiceNote) else outgoingAttachments.createMessage(checked.message, params.items, names)
            created.also { transfers.enqueueSend(it.id) }
        }

        if (!checked.conversation.isNoteToSelf && params.scheduledAt == null) {
            requestFirstTransferPermission()
        }
        return stored
    }

    /**
     * [invoke] for one share sent to several chats at once: the same items in each, sent now, in chats with people.
     * Each is checked, then every row of every chat is stored in one transaction before any message is handed to the
     * transfer layer, so the first preparation of a source finds them all and gives each a copy of what it read
     * ([OutgoingAttachmentRepository.createMessages]). At Maximum the hand-overs take turns a gap apart
     * ([ChatSpacing.inTurn]) after this returns; each message is held back from the transfer layer until its turn.
     *
     * @return the messages as stored, `SENDING`
     * @throws AppError.ValidationError as [invoke] does, and [FIELD_CONVERSATION] for a whistle thread; nothing is
     *   stored for any chat then
     */
    suspend fun toSeveral(params: List<SendAttachmentsParams>): List<Message> {
        val items = params.first().items
        require(params.all { it.items == items && it.voiceNote == null && it.scheduledAt == null && !it.viewOnce }) { "One share, sent now" }
        val checked = params.map { checked(it) }
        if (checked.any { it.conversation.type == ConversationType.WHISTLE }) throw AppError.ValidationError("A whistle thread takes a share alone", field = FIELD_CONVERSATION)

        val stored = withContext(NonCancellable) {
            val spread = spacing.isMaximum
            // Held before the rows exist, so no running job takes one ahead of its turn
            if (spread) checked.forEach { transfers.holdSend(it.message.id) }
            val created = outgoingAttachments.createMessages(checked.map { it.message }, items, OutgoingNames.PICKED)
            // Every chat's rows are written: a closed or locked app loses none, and the transfer layer finds them again
            if (spread) scope.launch { handOverInTurn(created) } else created.forEach { handOver(it.id) }
            created
        }

        if (checked.any { !it.conversation.isNoteToSelf }) {
            requestFirstTransferPermission()
        }
        return stored
    }

    private suspend fun handOverInTurn(messages: List<Message>) {
        try {
            spacing.inTurn(messages, { it.senderId }) { handOver(it.id) }
        } finally {
            // A turn that did not come leaves its message to the next transfer job
            messages.forEach { transfers.releaseSend(it.id) }
        }
    }

    /** The rows are stored: a hand-over that fails leaves them for the transfer layer to find after the next PIN, and fails no chat. */
    private suspend fun handOver(messageId: String) {
        try {
            transfers.enqueueSend(messageId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "A share was not handed over: ${e.javaClass.simpleName}")
        }
    }

    /** A message that passed every check, and its conversation. */
    private class Checked(val message: Message, val conversation: Conversation)

    private suspend fun checked(params: SendAttachmentsParams): Checked {
        val voiceNote = params.voiceNote
        if (voiceNote != null) {
            if (params.items.isNotEmpty()) throw AppError.ValidationError("A voice note is sent alone", field = FIELD_VOICE_NOTE)
        } else {
            if (params.items.size !in 1..MAX_ITEMS) throw AppError.ValidationError("An attachment message carries 1 to $MAX_ITEMS items", field = FIELD_ITEMS)
            if (params.items.any { it.kind !in SENDABLE_KINDS }) throw AppError.ValidationError("This build sends files, photos, videos and voice notes only", field = FIELD_ITEMS)
            if (params.items.any { it.sentAsFile && it.kind != AttachmentKind.FILE }) throw AppError.ValidationError("Only a file is sent as a file", field = FIELD_ITEMS)
        }
        val caption = params.caption?.let(MessageText::withoutNul)?.trim().orEmpty()
        if (caption.length > AppConstants.Validation.MAX_MESSAGE_LENGTH || MessageText.isOverChatBudget(caption)) {
            throw AppError.ValidationError("Caption is too long", field = FIELD_CAPTION)
        }

        val conversation = messageRepository.getConversationById(params.conversationId)
            ?: throw AppError.ValidationError("Conversation not found", field = FIELD_CONVERSATION)
        if (conversation.status == ConversationStatus.CLOSED) throw AppError.ValidationError("This conversation takes no attachments", field = FIELD_CONVERSATION)
        val now = System.currentTimeMillis()
        val scheduledAt = params.scheduledAt
        if (scheduledAt != null) {
            if (!ScheduleRules.isAcceptable(scheduledAt, now)) throw AppError.ValidationError("A message is scheduled for a time to come", field = FIELD_TIME)
            if (!ScheduleRules.takes(conversation)) throw AppError.ValidationError("This conversation takes no scheduled message", field = FIELD_CONVERSATION)
        }
        val whistle = conversation.type == ConversationType.WHISTLE
        if (params.viewOnce) checkViewOnce(conversation, params, caption)
        if (whistle) checkWhistle(conversation, params)
        val note = conversation.isNoteToSelf

        val message = Message(
            id = UUID.randomUUID().toString(),
            conversationId = params.conversationId,
            senderId = params.senderId,
            content = caption,
            // A scheduled message's time stands in for the send's: the bubble sits at the bottom, in the order it will go
            timestamp = scheduledAt ?: now,
            status = if (scheduledAt != null) MessageStatus.SCHEDULED else MessageStatus.SENDING,
            type = (if (voiceNote != null) AttachmentKind.VOICE else params.items.first().kind).messageType,
            viewOnce = params.viewOnce,
            scheduledAt = scheduledAt,
        )
        return Checked(message, conversation)
    }

    /**
     * What a view-once message needs: one photo or video, no caption, no voice note, in a direct or
     * group chat that is not closed.
     *
     * @throws AppError.ValidationError over [FIELD_ITEMS]
     */
    private fun checkViewOnce(conversation: Conversation, params: SendAttachmentsParams, caption: String) {
        val item = params.items.singleOrNull()
        val takesIt = params.voiceNote == null &&
            caption.isEmpty() &&
            item != null &&
            (item.kind == AttachmentKind.IMAGE || item.kind == AttachmentKind.VIDEO) &&
            (conversation.type == ConversationType.DIRECT || conversation.type == ConversationType.GROUP)
        if (!takesIt) throw AppError.ValidationError("View once is one photo or video with no caption in a chat with people", field = FIELD_ITEMS)
    }

    /**
     * What a whistle thread refuses, in this order: a thread that is not active, or
     * whose record lists no `attachments/1`; a photo sent as a file; an item of a kind the thread
     * does not receive; an item whose padded size, where it is known now, is over its `max_bytes`.
     *
     * @throws AppError.ValidationError of the [AttachmentRefusal]
     */
    private suspend fun checkWhistle(conversation: Conversation, params: SendAttachmentsParams) {
        if (conversation.status != ConversationStatus.ACTIVE) throw AttachmentRefusal.NOT_ACCEPTED.error()
        val support = whistleAttachments.support(conversation.id) as? PeerAttachmentSupport.Supported
            ?: throw AttachmentRefusal.NOT_ACCEPTED.error()
        if (params.items.any { it.sentAsFile }) throw AttachmentRefusal.PHOTO_AS_FILE.error()
        val voiceNote = params.voiceNote
        val kinds = if (voiceNote != null) listOf(AttachmentKind.VOICE) else params.items.map { it.kind }
        if (kinds.any { it !in support.receive }) throw AttachmentRefusal.KIND_NOT_ACCEPTED.error()
        val sized = if (voiceNote != null) {
            listOf(AttachmentKind.VOICE to voiceNote.paddedSize)
        } else {
            params.items.mapNotNull { item -> outgoingAttachments.paddedSizeOf(item)?.let { item.kind to it } }
        }
        if (sized.any { (kind, paddedSize) -> !support.accepts(kind, paddedSize) }) throw AttachmentRefusal.TOO_LARGE.error()
    }

    /** The shared flow's first-transfer request; it never stops the send (`docs/protocols/attachments.md`, "On the device"). */
    private suspend fun requestFirstTransferPermission() {
        try {
            requestNotificationPermission(RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.FIRST_TRANSFER))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Notification permission not requested: ${e.javaClass.simpleName}")
        }
    }
}
