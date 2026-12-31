package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.snapshotFlow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.EditOutcome
import com.nyx.nyxchat.domain.chat.EditRules
import com.nyx.nyxchat.domain.chat.MentionDraft
import com.nyx.nyxchat.domain.chat.MentionPick
import com.nyx.nyxchat.domain.chat.ScheduleRules
import com.nyx.nyxchat.domain.chat.usecase.ChatDraft
import com.nyx.nyxchat.domain.chat.usecase.EditMessageUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.SaveDraftUseCase
import com.nyx.nyxchat.domain.chat.usecase.SendMessageParams
import com.nyx.nyxchat.domain.chat.usecase.SendMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.ScheduleMessageParams
import com.nyx.nyxchat.domain.message.schedule.ScheduleMessageUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The composer's text: the draft, a reply or an edit it carries, and the send or schedule of it.
 * With a voice note or attachments pending, the send is theirs ([ChatVoice], [ChatAttachments]).
 */
internal class ChatComposer(
    private val chat: ChatSession,
    private val links: LinkPreviewLoader,
    private val voice: ChatVoice,
    private val attachments: ChatAttachments,
    private val getChatMessagesUseCase: GetChatMessagesUseCase,
    private val sendMessageUseCase: SendMessageUseCase,
    private val editMessageUseCase: EditMessageUseCase,
    private val scheduleMessageUseCase: ScheduleMessageUseCase,
    private val saveDraftUseCase: SaveDraftUseCase,
) {
    private val messageSendingState = MutableStateFlow<OperationState<Message>>(OperationState.Idle)

    /** The members picked from the mention list for the text in the field; [MentionDraft.resolve] finds their `@Name` in what is sent. */
    private var picks: List<MentionPick> = emptyList()

    /** A member was picked from the mention list: its `@Name` is in the field, and a mention once sent. */
    fun onMentionPicked(did: String, name: String) {
        picks = picks + MentionPick(did, name)
    }

    /** The mentions of [text], the text that leaves, in a group chat only. */
    private fun mentionsOf(text: String): List<Mention> = if (chat.state.value.isGroup) MentionDraft.resolve(text, picks) else emptyList()

    private var draftObserved = false
    private var savedDraft = ChatDraft(null, null)

    /** Shows the state of the text send in [ChatUiState.messageSendingState]. */
    fun observeSendingState() {
        chat.scope.launch {
            messageSendingState.collect { sendingState ->
                chat.state.value = chat.state.value.copy(messageSendingState = sendingState)
            }
        }
    }

    /**
     * Picks [messageId] as the message the next text replies to.
     *
     * The quote is read from the stored row: its kind from the first attachment, its text from the
     * content, which is the caption of an attachment message. Ignored where a reply cannot be sent
     * and for a message that is not here (a system row, or one deleted since).
     */
    fun startReply(messageId: String) {
        val state = chat.state.value
        if (!state.canReply) return
        val original = state.messages.firstOrNull { it.id == messageId && it.type != MessageType.SYSTEM } ?: return
        chat.state.update { it.copy(replyingTo = quote(original)) }
    }

    /** The reply the composer holds and the local id of the message it quotes, which the wire quote does not carry. */
    private var quoted: Pair<ReplyTo, String>? = null

    private fun quote(original: Message): ReplyTo = quoteOf(original).also { quoted = it to original.id }

    // The quote names the original by the DID and id it travelled under, which the peers know it by
    private fun quoteOf(original: Message) = ReplyTo(
        id = original.wireId,
        senderId = original.wireSenderId,
        kind = replyKindOf(original),
        text = original.content.takeIf { MessageText.hasText(it) }?.let(ReplyToCodec::snippetOf),
    )

    /**
     * Puts the draft the conversation row holds in the composer, once, with the reply it carried if
     * that message is still here, and from then on keeps the row in step with the composer: text
     * saved 500 ms after the last keystroke, a cleared field at once. Edit mode saves the draft it
     * interrupted, and a chat with no composer (closed, left, blocked) holds no draft.
     */
    @OptIn(FlowPreview::class)
    suspend fun openDraft(conversation: Conversation) {
        if (draftObserved) return
        draftObserved = true
        savedDraft = ChatDraft(conversation.draftText, conversation.draftReplyToId)
        conversation.draftText?.let { text ->
            val original = conversation.draftReplyToId
                ?.let { getChatMessagesUseCase.message(it) }
                ?.takeIf { it.conversationId == chat.conversationId && it.type != MessageType.SYSTEM }
            chat.setInput(text)
            chat.state.update { it.copy(replyingTo = original?.let(::quote)) }
            links.onDraftChanged(text)
        }
        chat.scope.launch {
            chat.state
                .filter { it.conversation != null }
                .map { composerDraft(it) }
                .distinctUntilChanged()
                // A draft equal to the saved one goes on too: it ends the wait of the text typed before it. [saveDraft] writes it once
                .debounce { if (it.text == null) 0L else DRAFT_DEBOUNCE_MS }
                .collect(::saveDraft)
        }
    }

    /** The draft saved when the screen goes, for what the debounce has not written yet. */
    fun flushDraft() {
        if (draftObserved && chat.state.value.conversation != null) saveDraft(composerDraft(chat.state.value))
    }

    private fun saveDraft(draft: ChatDraft) {
        if (draft == savedDraft) return
        savedDraft = draft
        saveDraftUseCase(chat.conversationId, draft)
    }

    private fun composerDraft(state: ChatUiState): ChatDraft {
        // A chat that is not set up here yet gets its composer later: the draft it holds stays
        if (state.chatSetup != null) return savedDraft
        if (!state.showsComposer) return ChatDraft(null, null)
        val held = draftBeforeEdit.takeIf { state.isEditing }
        if (state.isEditing && held == null) return savedDraft
        val text = (held?.text ?: state.messageInput).takeIf { MessageText.hasText(it) }
        val reply = if (held != null) held.replyingTo else state.replyingTo
        val replyToId = reply?.takeIf { text != null }?.let { quote ->
            quoted?.takeIf { it.first == quote }?.second
                ?: state.messages.firstOrNull { it.wireId == quote.id && it.wireSenderId == quote.senderId }?.id
        }
        return ChatDraft(text, replyToId)
    }

    // Edit mode

    /** What the composer held when edit mode began, put back when it ends. */
    private class DraftBeforeEdit(val text: String, val replyingTo: ReplyTo?, val picks: List<MentionPick>)

    private var draftBeforeEdit: DraftBeforeEdit? = null

    /**
     * Puts the composer in edit mode on [messageId]: the field takes the message's text, its link
     * preview is kept until the link leaves the text, and the draft and the reply the composer held
     * wait for the mode to end. Ignored where the composer takes nothing, while searching, in edit
     * mode already, and for a message [EditRules] does not let us edit.
     */
    fun startEdit(messageId: String) {
        val state = chat.state.value
        if (state.isEditing || !state.showsComposer || !state.canSendMessage || state.isSearching) return
        val message = state.messages.firstOrNull { it.id == messageId } ?: return
        if (!EditRules.canEdit(message, state.conversation, isOwnMessage(message.senderId, state.currentUserDid))) return
        draftBeforeEdit = DraftBeforeEdit(state.messageInput, state.replyingTo, picks)
        // The names the message mentions are in its text; they are picks again, so an edit around them keeps them
        picks = message.mentions.map { MentionPick(it.did, message.content.substring(it.start + 1, it.end)) }
        links.clear()
        val held = message.linkPreview?.takeIf { message.content.contains(it.url) }
        chat.setInput(message.content)
        chat.state.update {
            it.copy(
                editing = EditingMessage(message.id, message.content),
                replyingTo = null,
                messageTooLong = false,
                linkPreviewDraft = held?.let { preview -> LinkPreviewDraft.Ready(preview.url, preview) },
            )
        }
    }

    /** The edit bar's X: edit mode ends and the draft the composer held comes back. */
    fun cancelEdit() = endEdit()

    private fun endEdit() {
        val before = draftBeforeEdit
        draftBeforeEdit = null
        if (!chat.state.value.isEditing) return
        links.clear()
        picks = before?.picks.orEmpty()
        chat.setInput(before?.text.orEmpty())
        chat.state.update {
            it.copy(
                editing = null,
                replyingTo = before?.replyingTo,
                messageTooLong = false,
            )
        }
        links.onDraftChanged(before?.text.orEmpty())
    }

    /**
     * Saves the edit: the text the field holds, trimmed, replaces the message's, with the link
     * preview that is still in it. Edit mode ends at once, as a send clears the field, and a refusal
     * (the message stopped being ours to edit since) is told through the transient messages. An
     * unchanged text ends the mode and sends nothing.
     */
    private fun sendEdit(editing: EditingMessage) {
        val state = chat.state.value
        if (!state.canSendMessage) return
        val text = state.messageInput.trim()
        if (!MessageText.hasText(text)) return
        if (MessageText.isOverChatBudget(text)) {
            chat.showMessage(R.string.error_message_too_long)
            return
        }
        if (text == editing.original.trim()) {
            endEdit()
            return
        }
        val preview = (state.linkPreviewDraft as? LinkPreviewDraft.Ready)?.preview?.takeIf { text.contains(it.url) }
        val mentions = mentionsOf(text)
        endEdit()
        chat.scope.launch {
            try {
                when (editMessageUseCase(editing.messageId, text, preview, mentions)) {
                    EditOutcome.EDITED, EditOutcome.UNCHANGED -> Unit
                    EditOutcome.INVALID -> chat.showMessage(R.string.error_message_too_long)
                    EditOutcome.REFUSED -> chat.showMessage(R.string.message_edit_refused)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds.
                Logger.e(TAG, "Edit failed: ${e.javaClass.simpleName}")
                chat.showMessage(R.string.message_edit_refused)
            }
        }
    }

    /**
     * Ends edit mode when the message being edited is no longer ours to edit: deleted, expired or
     * removed while the composer held it. What the composer held before comes back. The window is
     * not the history: a message that is not in it is looked up by id first, so one that merely
     * scrolled out of the window (a new arrival pushing the oldest row out) keeps its edit.
     */
    suspend fun leaveEditIfGone(messages: List<Message>, conversation: Conversation?) {
        val editing = chat.state.value.editing ?: return
        val message = messages.firstOrNull { it.id == editing.messageId }
            ?: getChatMessagesUseCase.message(editing.messageId)?.takeIf { it.conversationId == chat.conversationId }
        val own = message != null && isOwnMessage(message.senderId, chat.state.value.currentUserDid)
        if (message != null && EditRules.canEdit(message, conversation, own)) return
        // The mode may have ended, or moved to another message, while the row was being read
        if (chat.state.value.editing?.messageId == editing.messageId) endEdit()
    }

    /** Drops the pending reply; the draft stays. */
    fun cancelReply() {
        chat.state.update { it.copy(replyingTo = null) }
    }

    /**
     * Update message input text
     */
    fun updateMessageInput(text: String) {
        chat.setInput(text)
        chat.state.update { it.copy(messageTooLong = false) }
        links.onDraftChanged(text)
    }

    /**
     * Follows what is typed into [ChatSession.input] into [ChatUiState.messageInput] and the link
     * preview. The field is the source of the text, so typing is never overwritten by a state that
     * has not caught up with it.
     */
    fun observeTyping() {
        chat.scope.launch {
            snapshotFlow { chat.input.text.toString() }.collect { text ->
                if (text == chat.state.value.messageInput) return@collect
                chat.state.update { it.copy(messageInput = text, messageTooLong = false) }
                links.onDraftChanged(text)
            }
        }
    }

    /**
     * Send a new message
     *
     * With attachments pending the draft is their caption and the message is theirs
     * (`sendAttachments`); otherwise it is a text.
     *
     * The row is stored as typed, only trimmed; the repository removes U+0000 when it packs the
     * body (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). A draft of nothing but U+0000 and whitespace would leave
     * as an empty or blank body, so it is ignored like an empty one.
     */
    fun sendMessage() {
        chat.state.value.editing?.let { editing ->
            sendEdit(editing)
            return
        }
        if (chat.state.value.pendingVoiceNote != null) {
            voice.sendVoiceNote()
            return
        }
        if (chat.state.value.hasPendingAttachments) {
            attachments.sendAttachments()
            return
        }

        val messageText = chat.state.value.messageInput.trim()
        if (!MessageText.hasText(messageText)) return

        // A whistle that is still PENDING has no thread DID to address, and a CLOSED one has been
        // torn down on both sides. The composer is disabled while PENDING, and absent once CLOSED
        // or while the conversation has not loaded ([ChatUiState.showsComposer]); this is the
        // guard for anything that reaches the method anyway (a hardware keyboard's send key, a
        // stale recomposition).
        if (!chat.state.value.canSendMessage) return

        // the protocol: the organisation gateway ACKs and drops a whistle message over the limit with no
        // receipt, so it would sit at SENT and never arrive. The composer hides Send past the
        // limit; this is the guard behind it. The draft stays so nothing typed is lost.
        if (chat.state.value.isMessageOverLimit) {
            chat.state.update { it.copy(messageTooLong = true) }
            return
        }

        // Every chat text is held to the byte budget that keeps its frames under the app's frame
        // budget (docs/protocols/attachments.md, "Limits"); the use case would refuse it after the draft is cleared,
        // where nothing shows it. Direct and group chats show no counter, so Send stays and this
        // says why nothing left. A whistle draft never gets here over the budget: its 16 000
        // characters take at most 96 000 bytes, and the limit above refuses it first.
        if (MessageText.isOverChatBudget(messageText)) {
            chat.showMessage(R.string.error_message_too_long)
            return
        }

        val conversation = chat.state.value.conversation
        if (conversation == null) {
            chat.handleError(IllegalStateException("Cannot send message: conversation not loaded"))
            return
        }

        val senderDid = conversation.participants.find { it.isCurrentUser }?.userId
        if (senderDid == null) {
            chat.handleError(IllegalStateException("Cannot send message: sender DID not found in conversation"))
            return
        }

        // Clear input immediately for better UX, and the reply with it: it belongs to this text.
        // The link preview goes along when its link is still in the text, and then clears.
        val replyTo = chat.state.value.replyingTo
        val linkPreview = (chat.state.value.linkPreviewDraft as? LinkPreviewDraft.Ready)?.preview?.takeIf { messageText.contains(it.url) }
        val sentPicks = picks
        val mentions = mentionsOf(messageText)
        picks = emptyList()
        chat.setInput("")
        chat.state.update { it.copy(replyingTo = null) }
        links.clear()

        val params = SendMessageParams(
            conversationId = chat.conversationId,
            content = messageText,
            senderId = senderDid, // Use pairwise DID from participant
            replyTo = replyTo,
            linkPreview = linkPreview,
            mentions = mentions,
        )
        chat.scope.launch(chat.exceptionHandler) {
            messageSendingState.value = OperationState.Loading
            try {
                messageSendingState.value = OperationState.Success(sendMessageUseCase(params))
            } catch (e: CancellationException) {
                // The use case runs the send in the application scope: leaving the chat ends this
                // wait, not the send
                throw e
            } catch (e: Exception) {
                // The use case threw before anything was stored, so no row exists to retry: the text
                // goes back to the composer and the failure is said
                Logger.w(TAG, "The message was not stored: ${e.javaClass.simpleName}")
                chat.handleError(e, showGlobalBanner = false)
                messageSendingState.value = OperationState.Error(e.message ?: "An error occurred")
                restoreDraft(messageText, replyTo, sentPicks)
                chat.showMessage(
                    if (e is AppError.ValidationError) R.string.error_message_too_long else R.string.chat_send_failed_draft_restored,
                )
            }
        }
    }

    /**
     * Puts a text whose send failed before it was stored back in the composer, with its reply. If
     * the person has typed something new meanwhile, the old text goes in front of it, so neither is lost.
     * The members picked for it come back with it.
     */
    private fun restoreDraft(text: String, replyTo: ReplyTo?, sentPicks: List<MentionPick>) {
        picks = sentPicks + picks
        val typed = chat.state.value.messageInput
        chat.setInput(if (typed.isBlank()) text else text + "\n" + typed)
        chat.state.update { it.copy(replyingTo = it.replyingTo ?: replyTo) }
    }

    /**
     * Schedules the draft for [at] in place of sending it: the text, or the pending attachments
     * with the draft as their caption, is stored on this device as a scheduled message and goes at
     * its time. Held to the rules of a send, and to a time that is in the future; a refusal brings the
     * draft back, since nothing was stored, and says why through the transient messages.
     */
    fun scheduleDraft(at: Long) {
        val state = chat.state.value
        if (!state.canScheduleDraft) return
        if (!ScheduleRules.isAcceptable(at, System.currentTimeMillis())) {
            chat.showMessage(R.string.schedule_past_time)
            return
        }
        if (state.hasPendingAttachments) {
            attachments.sendAttachments(scheduledAt = at)
            return
        }
        val messageText = state.messageInput.trim()
        if (!MessageText.hasText(messageText)) return
        if (state.isMessageOverLimit) {
            chat.state.update { it.copy(messageTooLong = true) }
            return
        }
        if (MessageText.isOverChatBudget(messageText)) {
            chat.showMessage(R.string.error_message_too_long)
            return
        }
        val senderDid = state.conversation?.participants?.find { it.isCurrentUser }?.userId
        if (senderDid == null) {
            chat.handleError(IllegalStateException("Cannot schedule message: sender DID not found in conversation"))
            return
        }

        val replyTo = state.replyingTo
        val linkPreview = (state.linkPreviewDraft as? LinkPreviewDraft.Ready)?.preview?.takeIf { messageText.contains(it.url) }
        val sentPicks = picks
        val mentions = mentionsOf(messageText)
        picks = emptyList()
        chat.setInput("")
        chat.state.update { it.copy(replyingTo = null) }
        links.clear()

        chat.scope.launch {
            try {
                scheduleMessageUseCase(
                    ScheduleMessageParams(
                        conversationId = chat.conversationId,
                        content = messageText,
                        senderId = senderDid,
                        at = at,
                        replyTo = replyTo,
                        linkPreview = linkPreview,
                        mentions = mentions,
                    ),
                )
                chat.showMessage(R.string.schedule_done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing was stored: the draft comes back unless the user has typed on meanwhile
                if (chat.state.value.messageInput.isEmpty()) {
                    chat.setInput(messageText)
                    picks = sentPicks
                }
                chat.state.update { current -> current.copy(replyingTo = current.replyingTo ?: replyTo) }
                // The kind and the field only: they name a rule, never the user's text
                Logger.w(TAG, "Schedule refused: ${e.javaClass.simpleName} ${(e as? AppError.ValidationError)?.field.orEmpty()}")
                chat.showMessage(
                    if ((e as? AppError.ValidationError)?.field == ScheduleMessageUseCase.FIELD_TIME) R.string.schedule_past_time else R.string.schedule_error_not_scheduled,
                )
            }
        }
    }

    private companion object {
        const val DRAFT_DEBOUNCE_MS = 500L
    }
}
