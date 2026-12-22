package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentSendUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentParams
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentUseCase
import com.nyx.nyxchat.domain.message.usecase.ResendMessageUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger

/**
 * What a tap on a message's own controls does: retry a failed one, and act on an attachment tile
 * (download, cancel, open, play, export).
 */
internal class ChatMessageActions(
    private val chat: ChatSession,
    private val voicePlayback: VoicePlayback,
    private val attachmentExport: AttachmentExportController,
    private val navigationHandler: NavigationHandler,
    private val resendMessageUseCase: ResendMessageUseCase,
    private val downloadAttachmentUseCase: DownloadAttachmentUseCase,
    private val cancelAttachmentDownloadUseCase: CancelAttachmentDownloadUseCase,
    private val cancelAttachmentSendUseCase: CancelAttachmentSendUseCase,
) {
    /**
     * Re-sends a message that failed, from the "tap to retry" affordance on its row.
     *
     * A failed retry raises nothing for an ordinary message: the row already renders the message's
     * own status, which the resend drives from SENDING back to FAILED through the messages flow, so
     * the outcome is visible exactly where the user tapped. A whistle whose open is not confirmed
     * again keeps its row `FAILED` throughout, so that failure is said. The log line is for
     * diagnosis only. Nothing is retried where [ChatUiState.canRetrySend] is false.
     */
    fun onRetryMessage(messageId: String) {
        if (messageId.isBlank() || !chat.state.value.canRetrySend) return

        chat.launchWithErrorHandling {
            resendMessageUseCase(messageId).onFailure { throwable ->
                Logger.w(TAG, "Retry did not deliver the message: ${throwable.javaClass.simpleName}")
                if (throwable is ResendMessageUseCase.WhistleOpenNotSentException) {
                    chat.showMessage(R.string.chat_resend_whistle_failed)
                }
            }
        }
    }

    /**
     * A tap on an attachment tile, or on the control inside it or under its bubble
     * (`docs/protocols/attachments.md`, "On the device"). Each action goes to the layer that owns it: a download and its
     * stop to the transfer layer, a cancel or a retry to the message's send, a voice note to the
     * one player of this chat, an image or a video to the viewer screen, and the export menu to
     * the export controller.
     */
    fun onAttachmentAction(item: AttachmentUi, action: AttachmentAction) {
        when (action) {
            AttachmentAction.DOWNLOAD -> downloadAttachment(item.id)
            AttachmentAction.CANCEL_DOWNLOAD -> cancelAttachmentDownload(item.id)
            AttachmentAction.CANCEL -> cancelAttachmentMessage(item.messageId)
            AttachmentAction.RETRY -> onRetryMessage(item.messageId)
            AttachmentAction.OPEN -> openAttachment(item.id)
            AttachmentAction.PLAY -> voicePlayback.toggle(item.id, AttachmentKind.VOICE, item.durationMs)
            AttachmentAction.EXPORT -> attachmentExport.open(item)
        }
    }

    /** A tap or a drag on a voice note's track: [fraction] (0 to 1) of the way through it. */
    fun onVoiceSeek(item: AttachmentUi, fraction: Float) {
        voicePlayback.seekTo(item.id, AttachmentKind.VOICE, item.durationMs, fraction)
    }

    /** A tap on the speed chip of the voice note that is open: the next speed, for it and the notes after it. */
    fun onVoiceSpeedCycle() {
        voicePlayback.cycleSpeed()
    }

    /**
     * Fetches a received item the automatic downloads left alone. The bubble follows the
     * item's own state through the messages flow, so a refusal (the item is already here, or
     * gone) changes nothing and raises nothing: the tile shows what the row says.
     */
    private fun downloadAttachment(attachmentId: String) {
        if (attachmentId.isBlank()) return
        chat.launchWithErrorHandling {
            if (!downloadAttachmentUseCase(DownloadAttachmentParams(attachmentId))) {
                Logger.d(TAG, "Attachment not handed to the download job")
            }
        }
    }

    /**
     * Stops a received item's download where it is, from the control on its ring. What
     * landed is kept, and the tile goes back to Download through the messages flow; an item that
     * settled meanwhile is refused and the tile shows what the row says.
     */
    private fun cancelAttachmentDownload(attachmentId: String) {
        if (attachmentId.isBlank()) return
        chat.launchWithErrorHandling {
            if (!cancelAttachmentDownloadUseCase(attachmentId)) {
                Logger.d(TAG, "Attachment download not stopped: no longer downloading")
            }
        }
    }

    /**
     * Stops sending one of our attachment messages and deletes it, blobs first.
     * A message whose descriptor already left is beyond cancelling; the bubble stays as it is.
     */
    private fun cancelAttachmentMessage(messageId: String) {
        if (messageId.isBlank()) return
        chat.launchWithErrorHandling {
            if (!cancelAttachmentSendUseCase(messageId)) {
                Logger.d(TAG, "Attachment message not cancelled: already sent or gone")
            }
        }
    }

    /** A tap on the placeholder of a received view-once photo or video: the viewer opens on its item. */
    fun onViewOnceOpen(attachmentId: String) = openAttachment(attachmentId)

    /** Opens the viewer on an image or a video of this conversation. */
    private fun openAttachment(attachmentId: String) {
        if (attachmentId.isBlank() || chat.conversationId.isBlank()) return
        navigationHandler.navigate(Destinations.attachmentViewerRoute(chat.conversationId, attachmentId, fromChat = true)) {
            launchSingleTop = true
        }
    }
}
