package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning
import com.nyx.nyxchat.domain.attachment.usecase.CapturedPhotoParams
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsParams
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.HasSentWhistleImageUseCase
import com.nyx.nyxchat.domain.attachment.usecase.KeepCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.KeepCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveAttachmentSendFailuresUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveWhistleAttachmentSupportUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsParams
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartCameraVideoUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

/** A caption is held to the limits of a text of its chat. */
internal fun isCaptionTooLong(caption: String): Boolean = caption.length > AppConstants.Validation.MAX_MESSAGE_LENGTH || MessageText.isOverChatBudget(caption)

/**
 * The attachments of the composer (`docs/protocols/attachments.md`, "On the device"): the attach control and its sheet, the
 * pickers and the camera, the selection the chips show, and the send of it, with the warnings a
 * whistle thread puts in front.
 */
internal class ChatAttachments(
    private val chat: ChatSession,
    private val links: LinkPreviewLoader,
    private val voice: ChatVoice,
    private val sendAttachmentsUseCase: SendAttachmentsUseCase,
    private val observeWhistleAttachmentSupportUseCase: ObserveWhistleAttachmentSupportUseCase,
    private val hasSentWhistleImageUseCase: HasSentWhistleImageUseCase,
    private val classifyPickedAttachmentsUseCase: ClassifyPickedAttachmentsUseCase,
    private val keepCapturedPhotoUseCase: KeepCapturedPhotoUseCase,
    private val discardCapturedPhotoUseCase: DiscardCapturedPhotoUseCase,
    private val startCameraVideoUseCase: StartCameraVideoUseCase,
    private val keepCameraVideoUseCase: KeepCameraVideoUseCase,
    private val discardCameraVideoUseCase: DiscardCameraVideoUseCase,
    private val observeAttachmentSendFailuresUseCase: ObserveAttachmentSendFailuresUseCase,
) {
    /** The send the whistle warnings on screen are for; null while none is up. */
    private var whistleSend: AttachmentSend? = null

    /** Reading whether a photo went out already, before the first warning shows. */
    private var whistleSendJob: Job? = null

    /**
     * Follows a whistle thread's record, so the attach control and the mic appear, change
     * and go as the record changes. Nothing is read for any other
     * conversation, nor before the row says which it is.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeWhistleAttachmentSupport() {
        chat.scope.launch {
            chat.state.map { it.isWhistle }
                .distinctUntilChanged()
                .flatMapLatest { whistle -> if (whistle) observeWhistleAttachmentSupportUseCase(chat.conversationId) else flowOf(null) }
                .catch { throwable ->
                    // The type only
                    Logger.w(TAG, "Whistle features stream failed: ${throwable.javaClass.simpleName}")
                    emit(null)
                }
                .collect { support -> chat.state.update { it.copy(whistleAttachmentSupport = support) } }
        }
    }

    /**
     * Follows why the attachment messages of this process failed for good (`docs/protocols/attachments.md`),
     * so a failed bubble says it beside Retry. The map covers every chat; the rows pick their own
     * messages out of it.
     */
    fun observeAttachmentSendFailures() {
        chat.scope.launch {
            observeAttachmentSendFailuresUseCase()
                .catch { throwable ->
                    Logger.w(TAG, "Attachment failure stream failed: ${throwable.javaClass.simpleName}")
                    emit(emptyMap())
                }
                .collect { failures ->
                    chat.state.update { it.copy(attachmentSendFailures = failures) }
                }
        }
    }

    /**
     * Sends the pending attachments as one message, the draft as their caption (`docs/protocols/attachments.md`, "On the device"
     * step 1). A photo whose chip has "Send as file" on becomes a file before the rows exist,
     * and it and an animated picture over the cap carry [OutgoingAttachment.sentAsFile] (the attachments protocol,
     * [PendingAttachment.toOutgoing]). The selection and the draft clear at once, as a text does; a
     * refusal brings them back, since nothing was stored, and says why through the transient messages.
     *
     * The caption is held to its own limit here, with the draft kept, rather than being refused by
     * the use case after the composer has cleared it.
     *
     * In a whistle thread the selection first passes the warnings of the attachments protocol (`confirmWhistleSend`).
     * With [scheduledAt] the message is scheduled for that time instead of sent; a whistle thread
     * takes none, so that never meets the warnings.
     */
    fun sendAttachments(scheduledAt: Long? = null) {
        val state = chat.state.value
        if (!state.canSendMessage) {
            Logger.w(TAG, "Attachments not sent: the conversation takes no message now")
            return
        }
        if (state.attachAvailability !is AttachmentSendAvailability.Available) {
            Logger.w(TAG, "Attachments not sent: ${state.attachAvailability}")
            chat.showMessage(R.string.attachment_error_not_available)
            return
        }
        if (state.viewOnceHoldsSend) {
            Logger.w(TAG, "Attachments not sent: view once is on for a selection that cannot be")
            return
        }
        val typed = state.messageInput
        val caption = typed.trim().takeIf { MessageText.hasText(it) }
        if (caption != null && isCaptionTooLong(caption)) {
            chat.showMessage(R.string.error_message_too_long)
            return
        }

        val conversation = state.conversation
        if (conversation == null) {
            chat.handleError(IllegalStateException("Cannot send attachments: conversation not loaded"))
            return
        }
        val senderDid = conversation.participants.find { it.isCurrentUser }?.userId
        if (senderDid == null) {
            chat.handleError(IllegalStateException("Cannot send attachments: sender DID not found in conversation"))
            return
        }

        val pending = state.pendingAttachments
        if (state.isWhistle) {
            confirmWhistleSend(AttachmentSend(pending, typed, caption, senderDid))
            return
        }
        dispatchAttachments(AttachmentSend(pending, typed, caption, senderDid), scheduledAt)
    }

    /**
     * Hands [send] to the use case. Its items leave the selection, and the draft clears; anything
     * that joined the selection meanwhile stays there. A refusal puts the items back ahead of it,
     * since nothing was stored.
     */
    fun dispatchAttachments(send: AttachmentSend, scheduledAt: Long? = null) {
        val (pending, typed, caption, senderDid) = send
        val items = pending.map { it.toOutgoing() }
        val sent = pending.map { it.sourceUri }.toSet()
        val viewOnce = chat.state.value.viewOnce
        chat.state.update { state ->
            // No reply travels with attachments in this phase, so the pending one goes rather than
            // staying armed for a text the user did not mean to quote with
            state.copy(
                pendingAttachments = state.pendingAttachments.filterNot { it.sourceUri in sent },
                viewOnce = false,
                replyingTo = null,
            )
        }
        chat.setInput("")
        // An attachment message carries no link preview
        links.clear()

        chat.scope.launch {
            try {
                sendAttachmentsUseCase(
                    SendAttachmentsParams(
                        conversationId = chat.conversationId,
                        senderId = senderDid,
                        caption = caption,
                        items = items,
                        viewOnce = viewOnce,
                        scheduledAt = scheduledAt,
                    ),
                )
                if (scheduledAt != null) chat.showMessage(R.string.schedule_done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A voice note recorded meanwhile goes alone: the selection gives way to it,
                // and a camera frame in it leaves memory
                if (voice.holdsVoice()) {
                    pending.filter { it.holdsMemory }.forEach { discardCapturedPhotoUseCase(it.sourceUri) }
                    if (e !is AppError.ValidationError) chat.handleError(e, showGlobalBanner = false)
                    chat.showMessage(refusalMessage(e))
                    return@launch
                }
                // Nothing was stored: the selection comes back, each photo's "send as file" and the
                // "View once" switch with it, and so does the draft unless the user has typed on meanwhile
                chat.state.update { current ->
                    current.copy(
                        pendingAttachments = pending + current.pendingAttachments.filterNot { it.sourceUri in sent },
                        viewOnce = viewOnce || current.viewOnce,
                    )
                }
                if (chat.state.value.messageInput.isEmpty()) chat.setInput(typed)
                if (e !is AppError.ValidationError) chat.handleError(e, showGlobalBanner = false)
                chat.showMessage(refusalMessage(e))
            }
        }
    }

    /**
     * Raises the warnings [send] waits on in a whistle thread: the photo warning before the
     * first photo the source sends there, then a sheet per document. None to show sends at once.
     * Should the thread's sent images not be readable, the photo warning shows: a warning too many
     * is the safe side.
     */
    private fun confirmWhistleSend(send: AttachmentSend) {
        if (whistleSend != null || whistleSendJob?.isActive == true) return
        whistleSendJob = chat.scope.launch {
            val hasSentImage = try {
                hasSentWhistleImageUseCase(chat.conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only
                Logger.w(TAG, "Whistle images not read: ${e.javaClass.simpleName}")
                false
            }
            val confirmations = whistleConfirmationsFor(send.items, hasSentImage)
            if (confirmations.isEmpty()) {
                dispatchAttachments(send)
                return@launch
            }
            whistleSend = send
            chat.state.update { it.copy(whistleConfirmations = confirmations) }
        }
    }

    /**
     * Continue on the photo warning, or Send on a document's sheet: a document takes the sheet's
     * name choice ([PendingAttachment.keepOriginalName]), and the next warning shows. After the
     * last, the message goes.
     */
    fun onWhistleWarningConfirmed() {
        val send = whistleSend ?: return
        val shown = chat.state.value.whistleConfirmation ?: return
        val confirmed = if (shown.warning == WhistleAttachmentWarning.DOCUMENT) {
            send.copy(items = send.items.map { if (it.sourceUri == shown.sourceUri) it.copy(keepOriginalName = shown.keepOriginalName) else it })
        } else {
            send
        }
        val remaining = chat.state.value.whistleConfirmations.drop(1)
        chat.state.update { it.copy(whistleConfirmations = remaining) }
        if (remaining.isNotEmpty()) {
            whistleSend = confirmed
            return
        }
        whistleSend = null
        dispatchAttachments(confirmed)
    }

    /** Cancel on any warning, or the back gesture: nothing is sent, and the selection stays as it was. */
    fun onWhistleWarningDismissed() {
        whistleSend = null
        chat.state.update { it.copy(whistleConfirmations = emptyList()) }
    }

    /** "Keep the original name" on the document sheet on screen; off by default. */
    fun onKeepOriginalNameChanged(keep: Boolean) {
        chat.state.update { state ->
            val shown = state.whistleConfirmation?.takeIf { it.warning == WhistleAttachmentWarning.DOCUMENT } ?: return@update state
            state.copy(whistleConfirmations = listOf(shown.copy(keepOriginalName = keep)) + state.whistleConfirmations.drop(1))
        }
    }

    /**
     * The attach control was tapped. Available: the sheet opens.
     */
    fun onAttachClicked() {
        val state = chat.state.value
        if (!state.canSendMessage) return
        // A voice note goes alone: it is sent or removed before anything is picked
        if (state.pendingVoiceNote != null) {
            chat.showMessage(R.string.attachment_error_voice_alone)
            return
        }
        when (state.attachAvailability) {
            AttachmentSendAvailability.Available -> {
                chat.state.update { it.copy(showAttachSheet = true) }
            }
            AttachmentSendAvailability.Hidden -> Unit
        }
    }

    fun onAttachSheetDismissed() {
        chat.state.update { it.copy(showAttachSheet = false) }
    }

    /** "Camera" on the sheet: the sheet gives way to the in-app camera. */
    fun onCameraRequested() {
        chat.state.update { it.copy(showAttachSheet = false, showCamera = true) }
    }

    fun onCameraClosed() {
        chat.state.update { it.copy(showCamera = false) }
    }

    /** A chip's edit control: the media editor opens on that photo, if the photo is still held and editable. */
    fun onEditPhoto(item: PendingAttachment) {
        chat.state.update { state ->
            val held = state.pendingAttachments.firstOrNull { it.sourceUri == item.sourceUri }
            if (held?.editable == true) state.copy(editingPhoto = held.sourceUri) else state
        }
    }

    /** The editor was closed with no edit kept: the original stays. */
    fun onEditPhotoClosed() {
        chat.state.update { it.copy(editingPhoto = null) }
    }

    /**
     * The editor kept an edited picture: it takes the original's place in the selection, and the
     * original is given back. The edit is held in memory like a camera frame, so it is a camera
     * photo when the original was one and a pasted image otherwise; it offers no "Send as file".
     * An edit whose original left the selection meanwhile is dropped again.
     */
    fun onPhotoEdited(sourceUri: String, editedUri: String) {
        var original: PendingAttachment? = null
        chat.state.update { state ->
            val held = state.pendingAttachments
            original = held.firstOrNull { it.sourceUri == sourceUri }
            if (original == null) return@update state.copy(editingPhoto = null)
            state.copy(
                editingPhoto = null,
                pendingAttachments = held.map { item ->
                    if (item.sourceUri != sourceUri) {
                        item
                    } else {
                        val origin = if (item.origin == AttachmentOrigin.CAMERA) AttachmentOrigin.CAMERA else AttachmentOrigin.PASTED
                        PendingAttachment(editedUri, AttachmentKind.IMAGE, origin)
                    }
                },
            )
        }
        // The original goes only once the selection holds the edit in its place
        val replaced = original
        if (replaced == null) {
            discardCapturedPhotoUseCase(editedUri)
        } else if (replaced.holdsMemory) {
            discardCapturedPhotoUseCase(sourceUri)
        }
    }

    /**
     * The camera took a photo: the frame is kept in memory, upright, and joins the selection as a
     * photo. A frame that cannot be read is said so; one that would pass the
     * item limit is dropped again.
     */
    fun onPhotoCaptured(jpeg: ByteArray, rotationDegrees: Int) {
        chat.state.update { it.copy(showCamera = false) }
        chat.launchWithErrorHandling {
            val kept = keepCapturedPhotoUseCase(CapturedPhotoParams(jpeg, rotationDegrees))
            if (kept == null) {
                chat.showMessage(R.string.attachment_error_capture_failed)
                return@launchWithErrorHandling
            }
            val added = addToSelection(listOf(PendingAttachment(kept.sourceUri, kept.kind, AttachmentOrigin.CAMERA)))
            if (!added) discardCapturedPhotoUseCase(kept.sourceUri)
        }
    }

    /**
     * The camera's video mode starts a recording: a fresh file under `tmp/` for it (the attachments protocol, "Camera
     * video"), or null when none can be made, and the camera says it could not record.
     */
    suspend fun newCameraVideo(): CameraVideoTarget? = try {
        startCameraVideoUseCase()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a message can name the path
        Logger.w(TAG, "Camera video not started: ${e.javaClass.simpleName}")
        null
    }

    /**
     * The camera finished a recording: the camera gives way and the video joins the selection as a
     * camera video, transcoded when the message goes. A recording that is gone or
     * empty is said so; one where no peer takes videos any more, or that would pass the item limit,
     * is deleted again.
     */
    fun onCameraVideoRecorded(sourceUri: String) {
        chat.state.update { it.copy(showCamera = false) }
        chat.launchWithErrorHandling {
            val kept = keepCameraVideoUseCase(sourceUri)
            if (kept == null) {
                chat.showMessage(R.string.attachment_error_record_failed)
                return@launchWithErrorHandling
            }
            if (!chat.state.value.offersVideo) {
                discardCameraVideoUseCase(sourceUri)
                chat.showMessage(R.string.attachment_error_not_available)
                return@launchWithErrorHandling
            }
            val added = addToSelection(listOf(PendingAttachment(kept.item.sourceUri, kept.item.kind, AttachmentOrigin.CAMERA, size = kept.size)))
            if (!added) discardCameraVideoUseCase(sourceUri)
        }
    }

    /** The camera dropped a recording, failed or abandoned: its file goes. */
    fun onCameraVideoDiscarded(sourceUri: String) {
        discardCameraVideoUseCase(sourceUri)
    }

    /** What the Photo Picker returned: photos and videos, a animated one going as an animated image, or as a file over the size cap. */
    fun onPhotosPicked(uris: List<String>) = addPicked(uris, fromPhotoPicker = true)

    /** What the document picker returned: files, whatever they hold. */
    fun onDocumentsPicked(uris: List<String>) = addPicked(uris, fromPhotoPicker = false)

    /**
     * What another app shared into this chat (`docs/protocols/attachments.md`, "On the device"): the text becomes the draft,
     * and the items enter the selection through the same two doors as the pickers, so the
     * availability checks, the whistle gating and the whistle warnings at Send apply unchanged.
     * Nothing is sent.
     *
     * The gates need the conversation (and a whistle's record), which load after the chat opens, so
     * this waits for them, up to [SHARED_IN_READY_TIMEOUT_MS]. Past that nothing is added and the
     * composer says attachments are not available.
     */
    fun onSharedIn(content: SharedContent) {
        chat.scope.launch {
            // Until the row says what the conversation is, nothing goes in: a whistle thread read as
            // a direct chat would skip its record's checks and the composer's learning guard
            withTimeoutOrNull(SHARED_IN_READY_TIMEOUT_MS) { chat.state.first { it.isReadyForSharedContent() } }
                ?: run {
                    chat.showMessage(R.string.attachment_error_not_available)
                    return@launch
                }
            content.text?.let { shared ->
                val held = chat.state.value.messageInput
                chat.setInput(if (held.isBlank()) shared else held + "\n" + shared)
                chat.state.update { it.copy(messageTooLong = false) }
                links.onDraftChanged(chat.state.value.messageInput)
            }
            addPicked(content.media, fromPhotoPicker = true)
            addPicked(content.documents, fromPhotoPicker = false)
        }
    }

    private fun ChatUiState.isReadyForSharedContent(): Boolean {
        if (conversation == null) return false
        return !isWhistle || whistleAttachmentSupport != null
    }

    /**
     * Images pasted into the field or inserted by the keyboard, already read out of the sender's
     * grant: they are kept in memory and enter the selection as a Photo Picker pick does, so an
     * animated one goes as an animated image and a whistle's gates apply. Refused while editing and where
     * attaching is unavailable; what does not enter the selection is dropped from memory.
     */
    fun onImagesReceived(read: () -> List<ReceivedImage?>) {
        if (!takesReceivedImages()) return
        chat.scope.launch {
            chat.state.update { it.copy(isAddingAttachments = true) }
            val results = try {
                withContext(readDispatcher) { read() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            chat.state.update { it.copy(isAddingAttachments = false) }
            val images = results.filterNotNull()
            if (images.size < results.size || images.isEmpty()) chat.showMessage(R.string.attachment_error_prepare)
            if (images.isEmpty()) return@launch
            if (!takesReceivedImages()) {
                images.forEach { it.bytes.fill(0) }
                return@launch
            }
            addPicked(images.map { keepCapturedPhotoUseCase.stage(it.bytes, it.mediaType) }, fromPhotoPicker = true, origin = AttachmentOrigin.PASTED)
        }
    }

    private fun takesReceivedImages(): Boolean = chat.state.value.let { !it.isEditing && it.attachAvailability is AttachmentSendAvailability.Available }

    /** Where received images are read; a test swaps it for its own. */
    var readDispatcher: CoroutineDispatcher = Dispatchers.IO

    private fun addPicked(
        uris: List<String>,
        fromPhotoPicker: Boolean,
        origin: AttachmentOrigin = if (fromPhotoPicker) AttachmentOrigin.PHOTO_PICKER else AttachmentOrigin.DOCUMENT,
    ) {
        val picked = uris.filter { it.isNotBlank() }
        if (picked.isEmpty()) return
        chat.launchWithErrorHandling {
            chat.state.update { it.copy(isAddingAttachments = true) }
            try {
                val classified = classifyPickedAttachmentsUseCase(ClassifyPickedAttachmentsParams(picked, fromPhotoPicker))
                if (classified.tooLarge.isNotEmpty()) chat.showMessage(R.string.attachment_error_too_large)
                if (classified.tooLong.isNotEmpty()) chat.showMessage(R.string.attachment_error_too_long)
                // A video only where a peer receives one; the picker asks for none elsewhere
                val (offered, refused) = classified.items.partition { it.item.kind != AttachmentKind.VIDEO || chat.state.value.offersVideo }
                if (refused.isNotEmpty()) chat.showMessage(R.string.attachment_error_not_available)
                // A whistle thread takes only what its record receives, and a picture from the Photo
                // Picker only as a still photo: an animation keeps the size of the screen it was made
                // on, so a source sends one only through Files, with the document's warning
                val (taken, notAccepted) = offered.partition { whistleTakes(it.item.kind, fromPhotoPicker) && !(chat.state.value.isWhistle && it.animated) }
                if (notAccepted.isNotEmpty()) chat.showMessage(R.string.attachment_error_not_accepted)
                addToSelection(
                    taken.map { pick ->
                        PendingAttachment(pick.item.sourceUri, pick.item.kind, origin, displayName = pick.displayName, size = pick.size, animated = pick.animated)
                    },
                )
            } finally {
                chat.state.update { it.copy(isAddingAttachments = false) }
                if (origin == AttachmentOrigin.PASTED) {
                    val held = chat.state.value.pendingAttachments.map { it.sourceUri }.toSet()
                    picked.filter { it !in held }.forEach(discardCapturedPhotoUseCase::invoke)
                }
            }
        }
    }

    /**
     * The chip's remove button: the item leaves the selection, its "send as file" with it, a
     * camera frame leaves memory, and a camera recording's file is deleted. "View once" goes off with
     * the last item only.
     */
    fun onRemoveAttachment(item: PendingAttachment) {
        chat.state.update { state ->
            val left = state.pendingAttachments.filterNot { it.sourceUri == item.sourceUri }
            state.copy(pendingAttachments = left, viewOnce = state.viewOnce && left.isNotEmpty())
        }
        if (item.holdsMemory) discardCaptured(item)
    }

    /**
     * "Send as file" on [item]'s chip: that photo alone leaves as a file, as picked. Only a
     * picked photo offers the choice ([PendingAttachment.offersSendAsFile]); any other item is left
     * as it is, and so is every item in a whistle thread ([ChatUiState.offersSendAsFile]).
     */
    fun onSendAsFileChanged(item: PendingAttachment, sendAsFile: Boolean) {
        if (!chat.state.value.offersSendAsFile) return
        chat.state.update { state ->
            state.copy(
                pendingAttachments = state.pendingAttachments.map { held ->
                    if (held.sourceUri == item.sourceUri && held.offersSendAsFile) held.copy(sendAsFile = sendAsFile) else held
                },
            )
        }
    }

    /**
     * Whether a pick of [kind] joins the selection in this conversation: anything outside a whistle
     * thread; there, a photo from the Photo Picker while the thread receives images, and a document
     * from Files while it receives files.
     */
    private fun whistleTakes(kind: AttachmentKind, fromPhotoPicker: Boolean): Boolean {
        val state = chat.state.value
        if (!state.isWhistle) return true
        return if (fromPhotoPicker) kind == AttachmentKind.IMAGE && state.offersPhotos else kind == AttachmentKind.FILE && state.offersFiles
    }

    /**
     * Adds [items] to the selection, each source once, up to [SendAttachmentsUseCase.MAX_ITEMS]
     * items in all; says so when some did not fit. Returns whether every item went in.
     *
     * A voice note goes alone: while one is recorded, or about to be, or held, a pick that
     * lands late (a cloud file read slowly, a camera frame still being kept) is refused, the note
     * kept, and the reason said.
     */
    private fun addToSelection(items: List<PendingAttachment>): Boolean {
        if (voice.holdsVoice()) {
            chat.showMessage(R.string.attachment_error_voice_alone)
            return false
        }
        var allAdded = true
        chat.state.update { state ->
            val known = state.pendingAttachments.map { it.sourceUri }.toSet()
            val fresh = items.filter { it.sourceUri !in known }.distinctBy { it.sourceUri }
            val room = SendAttachmentsUseCase.MAX_ITEMS - state.pendingAttachments.size
            allAdded = fresh.size <= room
            state.copy(pendingAttachments = state.pendingAttachments + fresh.take(maxOf(room, 0)))
        }
        if (!allAdded) chat.showMessage(R.string.attachment_error_too_many_items)
        return allAdded
    }

    /** Drops what the camera made for [item]: its frame from memory, or its recording from `tmp/`. */
    private fun discardCaptured(item: PendingAttachment) {
        if (item.kind == AttachmentKind.VIDEO) discardCameraVideoUseCase(item.sourceUri) else discardCapturedPhotoUseCase(item.sourceUri)
    }

    /** The screen is gone: a camera frame the selection still holds leaves memory, and a recording's file is deleted. */
    fun onCleared() {
        chat.state.value.pendingAttachments
            .filter { it.holdsMemory }
            .forEach(::discardCaptured)
    }

    companion object {
        /** How long a share into this chat waits for the conversation's gates to load. */
        internal const val SHARED_IN_READY_TIMEOUT_MS = 3_000L
    }
}
