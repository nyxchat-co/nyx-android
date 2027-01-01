package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingFailure
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingResult
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingStart
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingState
import com.nyx.nyxchat.domain.attachment.usecase.DiscardVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsParams
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetVoiceRecordingPausedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StopVoiceRecordingUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.sqrt

/**
 * The composer's voice note (`docs/protocols/attachments.md`, "On the device"): the mic's recording, the note it
 * leaves as the pending chip, and its send.
 */
internal class ChatVoice(
    private val chat: ChatSession,
    private val links: LinkPreviewLoader,
    private val voicePlayback: VoicePlayback,
    private val observeVoiceRecordingUseCase: ObserveVoiceRecordingUseCase,
    private val startVoiceRecordingUseCase: StartVoiceRecordingUseCase,
    private val stopVoiceRecordingUseCase: StopVoiceRecordingUseCase,
    private val discardVoiceRecordingUseCase: DiscardVoiceRecordingUseCase,
    private val setVoiceRecordingPausedUseCase: SetVoiceRecordingPausedUseCase,
    private val sendAttachmentsUseCase: SendAttachmentsUseCase,
    private val isScreenVisible: () -> Boolean,
) {
    private val meterState = MutableStateFlow(VoiceMeter())

    /** The time and the levels of the recording under way; empty while none is. */
    val meter: StateFlow<VoiceMeter> = meterState.asStateFlow()

    /** The voice note the composer holds ([ChatUiState.pendingVoiceNote]), with its key; one at most. */
    private var voiceDraft: VoiceNoteDraft? = null

    /** The mic's press, release and cancel, one after the other, so each acts on what the one before left. */
    private val voiceMutex = Mutex()

    /** A press of this screen's mic has started a recording, or may still: the screen ends it when it goes. */
    private var ownsVoiceRecording = false

    private var voiceHoldHintJob: Job? = null

    /** [onCleared] ran: whatever a recording still hands over is discarded. */
    private var isCleared = false

    /**
     * Follows the recording for the strip's time and waveform. One that ended by itself, at the 30-minute limit or
     * because the microphone failed, is kept as if the mic had been let go.
     */
    fun observeVoiceRecording() {
        chat.scope.launch {
            observeVoiceRecordingUseCase()
                .catch { throwable -> Logger.w(TAG, "Voice recording stream failed: ${throwable.javaClass.simpleName}") }
                .collect { recording ->
                    when (recording) {
                        is VoiceRecordingState.Recording -> if (chat.state.value.isRecordingVoice) {
                            meterState.update {
                                VoiceMeter(recording.elapsedMs, (it.levels + (sqrt(recording.level) * MAX_LEVEL).toInt()).takeLast(VOICE_LEVEL_BARS))
                            }
                        }
                        is VoiceRecordingState.Paused -> Unit
                        is VoiceRecordingState.Ended -> if (chat.state.value.isRecordingVoice) onVoiceRecordReleased()
                        VoiceRecordingState.Idle -> Unit
                    }
                }
        }
    }

    /**
     * Whether a voice note is recorded, is about to be, or is held, so nothing may join the
     * selection.
     */
    fun holdsVoice(): Boolean = ownsVoiceRecording || voiceDraft != null || chat.state.value.isRecordingVoice

    /**
     * Holds [draft] as the composer's voice note. A note that a failed send brought back meanwhile
     * gives way to this newer one. Nothing joins the selection while a note is recorded
     * (`addToSelection`); should a pick be there all the same, which a voice note cannot go with,
     * the new note is discarded and the reason said. After [onCleared] it is discarded.
     */
    private fun keepVoiceDraft(draft: VoiceNoteDraft) {
        if (isCleared) {
            draft.discard()
            return
        }
        if (chat.state.value.hasPendingAttachments) {
            draft.discard()
            chat.showMessage(R.string.attachment_error_voice_alone)
            return
        }
        voiceDraft?.let { replaced ->
            voicePlayback.stopIfOpen(replaced.playbackId)
            replaced.discard()
        }
        voiceDraft = draft
        chat.state.update { it.copy(pendingVoiceNote = draft.toPending()) }
    }

    private fun showVoiceHoldHint() {
        voiceHoldHintJob?.cancel()
        chat.state.update { it.copy(showVoiceHoldHint = true) }
        voiceHoldHintJob = chat.scope.launch {
            delay(VOICE_HOLD_HINT_MS)
            chat.state.update { it.copy(showVoiceHoldHint = false) }
        }
    }

    /**
     * Runs [block] on [voiceMutex], after every press, release and cancel before it. A failure of
     * the recording leaves no recording behind in the state and says the item could not be prepared.
     */
    private fun launchVoice(block: suspend () -> Unit) {
        chat.scope.launch {
            voiceMutex.withLock {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The type only
                    Logger.w(TAG, "Voice recording failed: ${e.javaClass.simpleName}")
                    endRecording()
                    chat.showMessage(R.string.attachment_error_prepare)
                }
            }
        }
    }

    /**
     * The mic was pressed, with the microphone granted: the recording starts, and the strip shows its
     * time. Nothing starts where the mic is not offered ([ChatUiState.showsVoiceRecorder]: not while
     * a pick is still being read), while a recording runs, or while the composer holds a note: there
     * is never more than one.
     */
    fun onVoiceRecordPressed() {
        val state = chat.state.value
        if (!state.showsVoiceRecorder || state.isRecordingVoice) return
        voiceHoldHintJob?.cancel()
        chat.state.update { it.copy(showVoiceHoldHint = false) }
        launchVoice {
            if (voiceDraft != null || chat.state.value.isRecordingVoice || !chat.state.value.showsVoiceRecorder) return@launchVoice
            ownsVoiceRecording = true
            voicePlayback.stop()
            val started = startVoiceRecordingUseCase()
            if (started == VoiceRecordingStart.STARTED) {
                chat.state.update { it.copy(isRecordingVoice = true, voiceCapture = it.voiceCapture.after(VoiceEvent.PRESS)) }
                return@launchVoice
            }
            ownsVoiceRecording = false
            Logger.w(TAG, "Voice recording not started: $started")
            chat.showMessage(if (started == VoiceRecordingStart.NO_ENCODER) R.string.attachment_error_prepare else R.string.attachment_error_microphone)
        }
    }

    /**
     * The mic was let go, or the recording has to stop (a call, the app lock, the limit, the screen
     * leaving, a locked recording too): the note becomes the composer's pending voice note (the attachments protocol:
     * whenever recording stops, the note is finalised). One shorter than a second was a tap, and
     * "Hold to record" shows instead. Runs to the end even when the screen goes meanwhile, so the
     * draft it hands over is discarded rather than lost.
     */
    fun onVoiceRecordReleased() = stopRecording(send = false)

    /** Send on a locked recording: it stops and its note goes out at once, with the draft as its caption. */
    fun onVoiceRecordSent() = stopRecording(send = true)

    private fun stopRecording(send: Boolean) {
        launchVoice {
            if (!chat.state.value.isRecordingVoice) return@launchVoice
            withContext(NonCancellable) {
                val result = stopVoiceRecordingUseCase()
                ownsVoiceRecording = false
                endRecording()
                when (result) {
                    is VoiceRecordingResult.Recorded -> {
                        keepVoiceDraft(result.draft)
                        if (send) sendVoiceNote()
                    }
                    is VoiceRecordingResult.Failed -> when (result.reason) {
                        VoiceRecordingFailure.TOO_SHORT -> showVoiceHoldHint()
                        VoiceRecordingFailure.NOT_PREPARED -> chat.showMessage(R.string.attachment_error_prepare)
                        // Nothing ran, or the lock screen covers the chat
                        VoiceRecordingFailure.NOT_RECORDING, VoiceRecordingFailure.LOCKED -> Unit
                    }
                }
            }
        }
    }

    /** The recording was slid towards the start edge, or deleted with the bin of a locked one: it ends and nothing is kept. */
    fun onVoiceRecordCancelled() {
        launchVoice {
            if (!chat.state.value.isRecordingVoice) return@launchVoice
            discardVoiceRecordingUseCase()
            ownsVoiceRecording = false
            endRecording()
        }
    }

    /** The held mic was slid up: the recording goes on without the finger. */
    fun onVoiceRecordLocked() {
        launchVoice {
            chat.state.update { it.copy(voiceCapture = it.voiceCapture.after(VoiceEvent.LOCK)) }
        }
    }

    /** The pause and resume of a locked recording; the note stays one, and the time paused is not in it. */
    fun onVoicePauseToggled() {
        launchVoice {
            val state = chat.state.value
            val next = state.voiceCapture.after(if (state.voiceCapture == VoiceCapture.PAUSED) VoiceEvent.RESUME else VoiceEvent.PAUSE)
            if (next == state.voiceCapture) return@launchVoice
            setVoiceRecordingPausedUseCase(next == VoiceCapture.PAUSED)
            chat.state.update { it.copy(voiceCapture = next) }
        }
    }

    /**
     * A voice note played to its end: the next message plays too when it is a voice note that is
     * here, so a run of them is heard in turn. Nothing chains while the screen is away or a note is
     * being recorded.
     */
    fun playNextVoiceNote(endedId: String) {
        val state = chat.state.value
        if (!isScreenVisible() || state.isRecordingVoice) return
        val next = nextVoiceNote(state.sortedMessages, endedId, state.currentUserDid) ?: return
        voicePlayback.toggle(next.id, AttachmentKind.VOICE, next.durationMs)
    }

    /** The play or pause on the pending voice note: it plays through the chat's one player, so a note in the list stops. */
    fun onVoiceDraftPlay() {
        val draft = voiceDraft ?: return
        voicePlayback.toggle(draft.playbackId, AttachmentKind.VOICE, draft.durationMs)
    }

    /** A tap or a drag on the pending voice note's track: [fraction] (0 to 1) of the way through it. */
    fun onVoiceDraftSeek(fraction: Float) {
        val draft = voiceDraft ?: return
        voicePlayback.seekTo(draft.playbackId, AttachmentKind.VOICE, draft.durationMs, fraction)
    }

    /** The pending voice note's remove button: it stops, and the draft goes, its file and its key with it. */
    fun onRemoveVoiceNote() {
        val draft = voiceDraft ?: return
        voicePlayback.stopIfOpen(draft.playbackId)
        voiceDraft = null
        chat.state.update { it.copy(pendingVoiceNote = null) }
        draft.discard()
    }

    /**
     * Sends the pending voice note, alone, with the draft as its caption (the attachments protocol; the caption rules of
     * `sendAttachments`). The chip and the draft clear at once; a refusal brings them back, since
     * nothing was stored, unless the composer holds something new by then or the note is gone, and
     * then the note is discarded. A screen that goes before the rows are stored discards it too.
     */
    fun sendVoiceNote() {
        val state = chat.state.value
        if (!state.canSendMessage) {
            Logger.w(TAG, "Voice note not sent: the conversation takes no message now")
            return
        }
        val draft = voiceDraft ?: run {
            Logger.w(TAG, "Voice note not sent: no recording is held")
            return
        }
        if (state.voiceAvailability !is AttachmentSendAvailability.Available) {
            Logger.w(TAG, "Voice note not sent: ${state.voiceAvailability}")
            chat.showMessage(R.string.attachment_error_not_available)
            return
        }
        val typed = state.messageInput
        val caption = typed.trim().takeIf { MessageText.hasText(it) }
        if (caption != null && (caption.length > AppConstants.Validation.MAX_MESSAGE_LENGTH || MessageText.isOverChatBudget(caption))) {
            chat.showMessage(R.string.error_message_too_long)
            return
        }
        val senderDid = state.conversation?.participants?.find { it.isCurrentUser }?.userId
        if (senderDid == null) {
            chat.handleError(IllegalStateException("Cannot send a voice note: sender DID not found in conversation"))
            return
        }

        // The file belongs to the message from here: nothing may still be reading it as a draft
        voicePlayback.stopIfOpen(draft.playbackId)
        voiceDraft = null
        chat.state.update { it.copy(pendingVoiceNote = null, replyingTo = null) }
        chat.setInput("")
        links.clear()

        chat.scope.launch {
            try {
                sendAttachmentsUseCase(
                    SendAttachmentsParams(
                        conversationId = chat.conversationId,
                        senderId = senderDid,
                        caption = caption,
                        items = emptyList(),
                        voiceNote = draft,
                    ),
                )
            } catch (e: CancellationException) {
                // Does nothing once the rows took the note
                draft.discard()
                throw e
            } catch (e: Exception) {
                val gone = (e as? AppError.ValidationError)?.field == SendAttachmentsUseCase.FIELD_VOICE_NOTE
                val current = chat.state.value
                if (gone || isCleared || voiceDraft != null || current.isRecordingVoice || current.hasPendingAttachments) {
                    draft.discard()
                } else {
                    voiceDraft = draft
                    chat.state.update { it.copy(pendingVoiceNote = draft.toPending()) }
                    if (chat.state.value.messageInput.isEmpty()) chat.setInput(typed)
                }
                if (e !is AppError.ValidationError) chat.handleError(e, showGlobalBanner = false)
                chat.showMessage(refusalMessage(e))
            }
        }
    }

    /** The screen is gone: a note the composer holds is discarded, and a recording this screen started is ended and deleted. */
    fun onCleared() {
        isCleared = true
        voiceDraft?.discard()
        voiceDraft = null
        if (ownsVoiceRecording) discardVoiceRecordingUseCase()
    }

    /** The recording is over: the composer shows none, and the next one's meter starts empty. */
    private fun endRecording() {
        chat.state.update { it.copy(isRecordingVoice = false, voiceCapture = it.voiceCapture.after(VoiceEvent.END)) }
        meterState.value = VoiceMeter()
    }

    companion object {
        /** How many levels are held for a waveform: enough bars for a wide window's composer. */
        internal const val VOICE_LEVEL_BARS = 128

        /** How long "Hold to record" stays under the composer after a tap on the mic. */
        internal const val VOICE_HOLD_HINT_MS = 2_000L
    }
}

/**
 * The voice note that follows [endedId] on its own: the next message of the list, which is nothing
 * but a voice note that plays now (downloaded, not failed or gone). It chains after notes received
 * only, and ends at any other message, a note still to download, or the end of the list.
 */
internal fun nextVoiceNote(messages: List<Message>, endedId: String, ownDid: String?): AttachmentUi? {
    val index = messages.indexOfFirst { message -> message.attachments.any { it.id == endedId } }
    if (index < 0 || messages[index].senderId == ownDid) return null
    val next = messages.getOrNull(index + 1) ?: return null
    val item = next.attachments.singleOrNull() ?: return null
    return item.toAttachmentUi(next.id, next.senderId == ownDid, next.status).takeIf { it.kind == AttachmentKind.VOICE && AttachmentAction.PLAY in it.actions }
}

/** The chip's view of [this] draft: its length, the name its player opens it by, and its levels for the track. */
private fun VoiceNoteDraft.toPending() = PendingVoiceNote(
    durationMs = durationMs,
    id = playbackId,
    waveform = waveform.takeIf { it.isNotEmpty() }?.let { levels -> fitWaveform(levels.map { it.toInt() and 0xFF }, WAVEFORM_BARS) },
)
