package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentSendUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.GetPlaybackSpeedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.HasSentWhistleImageUseCase
import com.nyx.nyxchat.domain.attachment.usecase.KeepCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.KeepCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveAttachmentSendFailuresUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveWhistleAttachmentSupportUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetPlaybackSpeedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetVoiceRecordingPausedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StopVoiceRecordingUseCase
import com.nyx.nyxchat.domain.chat.usecase.EditMessageUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.chat.usecase.MarkMessagesAsReadParams
import com.nyx.nyxchat.domain.chat.usecase.MarkMessagesAsReadUseCase
import com.nyx.nyxchat.domain.chat.usecase.SaveDraftUseCase
import com.nyx.nyxchat.domain.chat.usecase.SendMessageUseCase
import com.nyx.nyxchat.domain.control.usecase.SetChatTimerUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationMutedUseCase
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupMembersUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupSendersUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.LeaveGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.ObserveGroupAdminUseCase
import com.nyx.nyxchat.domain.group.usecase.RemoveGroupMemberUseCase
import com.nyx.nyxchat.domain.group.usecase.RenameGroupUseCase
import com.nyx.nyxchat.domain.keyboard.usecase.GetIncognitoKeyboardEnabledUseCase
import com.nyx.nyxchat.domain.linkpreview.usecase.BuildLinkPreviewUseCase
import com.nyx.nyxchat.domain.message.schedule.ScheduleMessageUseCase
import com.nyx.nyxchat.domain.message.usecase.ResendMessageUseCase
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageWindow
import com.nyx.nyxchat.domain.model.MuteDuration
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetGroupPictureUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.domain.whistle.usecase.WhistleThreadLinkUseCase
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.chat.components.line
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * ViewModel for individual chat screen
 * Handles conversation loading, message display, and message sending
 *
 * The screen's actions go to the part that owns them: [ChatComposer], [ChatAttachments], [ChatVoice],
 * [ChatConversationActions], [InChatSearch], [ChatWindow] and [ChatMessageActions]. They share this
 * ViewModel's state through a [ChatSession].
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val getChatMessagesUseCase: GetChatMessagesUseCase,
    private val getConversationByIdUseCase: GetConversationByIdUseCase,
    sendMessageUseCase: SendMessageUseCase,
    private val markMessagesAsReadUseCase: MarkMessagesAsReadUseCase,
    getGroupMembersUseCase: GetGroupMembersUseCase,
    getGroupSendersUseCase: GetGroupSendersUseCase,
    deleteConversationUseCase: DeleteConversationUseCase,
    globalModalManager: GlobalModalManager,
    setConversationMutedUseCase: SetConversationMutedUseCase,
    resendMessageUseCase: ResendMessageUseCase,
    closeWhistleUseCase: CloseWhistleUseCase,
    private val whistleThreadLinkUseCase: WhistleThreadLinkUseCase,
    leaveGroupUseCase: LeaveGroupUseCase,
    removeGroupMemberUseCase: RemoveGroupMemberUseCase,
    renameGroupUseCase: RenameGroupUseCase,
    setGroupPictureUseCase: SetGroupPictureUseCase,
    profilePictures: ProfilePictureRepository,
    observeGroupAdminUseCase: ObserveGroupAdminUseCase,
    newConversationRoutes: NewConversationRoutes,
    getGroupsWeWereRemovedFromUseCase: GetGroupsWeWereRemovedFromUseCase,
    private val observeChatSetupUseCase: ObserveChatSetupUseCase,
    sendAttachmentsUseCase: SendAttachmentsUseCase,
    observeWhistleAttachmentSupportUseCase: ObserveWhistleAttachmentSupportUseCase,
    hasSentWhistleImageUseCase: HasSentWhistleImageUseCase,
    classifyPickedAttachmentsUseCase: ClassifyPickedAttachmentsUseCase,
    keepCapturedPhotoUseCase: KeepCapturedPhotoUseCase,
    discardCapturedPhotoUseCase: DiscardCapturedPhotoUseCase,
    startCameraVideoUseCase: StartCameraVideoUseCase,
    keepCameraVideoUseCase: KeepCameraVideoUseCase,
    discardCameraVideoUseCase: DiscardCameraVideoUseCase,
    downloadAttachmentUseCase: DownloadAttachmentUseCase,
    cancelAttachmentSendUseCase: CancelAttachmentSendUseCase,
    cancelAttachmentDownloadUseCase: CancelAttachmentDownloadUseCase,
    exportAttachmentUseCase: ExportAttachmentUseCase,
    exportHandoverContracts: ExportHandoverContracts,
    observeAttachmentSendFailuresUseCase: ObserveAttachmentSendFailuresUseCase,
    voicePlaybackFactory: VoicePlaybackFactory,
    getPlaybackSpeedUseCase: GetPlaybackSpeedUseCase,
    setPlaybackSpeedUseCase: SetPlaybackSpeedUseCase,
    observeVoiceRecordingUseCase: ObserveVoiceRecordingUseCase,
    startVoiceRecordingUseCase: StartVoiceRecordingUseCase,
    stopVoiceRecordingUseCase: StopVoiceRecordingUseCase,
    discardVoiceRecordingUseCase: DiscardVoiceRecordingUseCase,
    setVoiceRecordingPausedUseCase: SetVoiceRecordingPausedUseCase,
    buildLinkPreviewUseCase: BuildLinkPreviewUseCase,
    getIncognitoKeyboardEnabledUseCase: GetIncognitoKeyboardEnabledUseCase,
    observeTorForAllUseCase: ObserveTorForAllUseCase,
    observeUpdateRequiredUseCase: ObserveUpdateRequiredUseCase,
    setChatTimerUseCase: SetChatTimerUseCase,
    editMessageUseCase: EditMessageUseCase,
    scheduleMessageUseCase: ScheduleMessageUseCase,
    saveDraftUseCase: SaveDraftUseCase,
    private val navigationHandler: NavigationHandler,
    savedStateHandle: SavedStateHandle,
) : BaseViewModel() {
    companion object {
        internal const val TAG = "ChatViewModel"

        /** What the shared flow holds before the database has answered; compared by identity. */
        private val INITIAL_CHAT_DATA = Pair<com.nyx.nyxchat.domain.model.Conversation?, MessageWindow>(null, MessageWindow(emptyList(), hasOlder = false))
    }

    // Extract conversation ID from navigation arguments
    private val conversationId: String = savedStateHandle.get<String>("conversationId") ?: ""

    private val _uiState = MutableStateFlow(ChatUiState(incognitoKeyboard = getIncognitoKeyboardEnabledUseCase()))
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    /**
     * One-shot confirmations and refusals (a whistle closed, a draft too long to send), as string
     * resource ids rather than resolved text: a ViewModel holds no `Context`, so the screen resolves
     * them in the user's current locale. `replay = 0` keeps a rotation
     * from re-toasting.
     */
    private val _transientMessages = MutableSharedFlow<Int>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val transientMessages: SharedFlow<Int> = _transientMessages.asSharedFlow()

    private val chat = ChatSession(
        conversationId = conversationId,
        scope = viewModelScope,
        state = _uiState,
        exceptionHandler = exceptionHandler,
        messages = _transientMessages,
        onError = ::handleError,
        launchGuarded = { showGlobalBanner, block -> launchWithErrorHandling(showGlobalBanner, block = block) },
    )

    /**
     * The one voice note playing in this chat (`docs/protocols/attachments.md`, "On the device"). It publishes into
     * [ChatUiState.voicePlayback]; a player that cannot be opened or that fails is reported once
     * as "Couldn't be opened".
     */
    private val voicePlayback: VoicePlayback = voicePlaybackFactory.create(
        scope = viewModelScope,
        onPlayback = { playback -> _uiState.update { it.copy(voicePlayback = playback) } },
        onFailure = { _transientMessages.tryEmit(R.string.attachment_state_unopenable) },
        storedSpeed = getPlaybackSpeedUseCase(),
        onSpeedChosen = { speed -> setPlaybackSpeedUseCase(speed) },
        onEnded = { attachmentId -> voice.playNextVoiceNote(attachmentId) },
    )

    /**
     * "Open with", "Share" and "Save to device" of this chat's received items (`docs/protocols/attachments.md`, "On the device"):
     * the menu, the confirmation and what is out in another app, kept here so a rotation
     * keeps them. Its refusals and its "Saved" go out as [transientMessages].
     */
    val attachmentExport = AttachmentExportController(
        scope = viewModelScope,
        exportAttachment = exportAttachmentUseCase,
        contracts = exportHandoverContracts,
        onMessage = { messageRes -> _transientMessages.tryEmit(messageRes) },
    )

    private val links = LinkPreviewLoader(chat, buildLinkPreviewUseCase)

    private val voice: ChatVoice = ChatVoice(
        chat = chat,
        links = links,
        voicePlayback = voicePlayback,
        observeVoiceRecordingUseCase = observeVoiceRecordingUseCase,
        startVoiceRecordingUseCase = startVoiceRecordingUseCase,
        stopVoiceRecordingUseCase = stopVoiceRecordingUseCase,
        discardVoiceRecordingUseCase = discardVoiceRecordingUseCase,
        setVoiceRecordingPausedUseCase = setVoiceRecordingPausedUseCase,
        sendAttachmentsUseCase = sendAttachmentsUseCase,
        isScreenVisible = { screenVisible },
    )

    private val attachments = ChatAttachments(
        chat = chat,
        links = links,
        voice = voice,
        sendAttachmentsUseCase = sendAttachmentsUseCase,
        observeWhistleAttachmentSupportUseCase = observeWhistleAttachmentSupportUseCase,
        hasSentWhistleImageUseCase = hasSentWhistleImageUseCase,
        classifyPickedAttachmentsUseCase = classifyPickedAttachmentsUseCase,
        keepCapturedPhotoUseCase = keepCapturedPhotoUseCase,
        discardCapturedPhotoUseCase = discardCapturedPhotoUseCase,
        startCameraVideoUseCase = startCameraVideoUseCase,
        keepCameraVideoUseCase = keepCameraVideoUseCase,
        discardCameraVideoUseCase = discardCameraVideoUseCase,
        observeAttachmentSendFailuresUseCase = observeAttachmentSendFailuresUseCase,
    )

    private val composer = ChatComposer(
        chat = chat,
        links = links,
        voice = voice,
        attachments = attachments,
        getChatMessagesUseCase = getChatMessagesUseCase,
        sendMessageUseCase = sendMessageUseCase,
        editMessageUseCase = editMessageUseCase,
        scheduleMessageUseCase = scheduleMessageUseCase,
        saveDraftUseCase = saveDraftUseCase,
    )

    private val chatWindow = ChatWindow(chat, getChatMessagesUseCase)

    private val search = InChatSearch(chat, chatWindow, getChatMessagesUseCase)

    private val unread = ChatUnread(chat, chatWindow, getChatMessagesUseCase)

    private val conversationActions = ChatConversationActions(
        chat = chat,
        search = search,
        navigationHandler = navigationHandler,
        deleteConversationUseCase = deleteConversationUseCase,
        globalModalManager = globalModalManager,
        setConversationMutedUseCase = setConversationMutedUseCase,
        closeWhistleUseCase = closeWhistleUseCase,
        leaveGroupUseCase = leaveGroupUseCase,
        removeGroupMemberUseCase = removeGroupMemberUseCase,
        renameGroupUseCase = renameGroupUseCase,
        setGroupPictureUseCase = setGroupPictureUseCase,
        profilePictures = profilePictures,
        getGroupMembersUseCase = getGroupMembersUseCase,
        getGroupSendersUseCase = getGroupSendersUseCase,
        observeGroupAdminUseCase = observeGroupAdminUseCase,
        newConversationRoutes = newConversationRoutes,
        getGroupsWeWereRemovedFromUseCase = getGroupsWeWereRemovedFromUseCase,
        observeChatSetupUseCase = observeChatSetupUseCase,
        setChatTimerUseCase = setChatTimerUseCase,
    )

    private val messageActions = ChatMessageActions(
        chat = chat,
        voicePlayback = voicePlayback,
        attachmentExport = attachmentExport,
        navigationHandler = navigationHandler,
        resendMessageUseCase = resendMessageUseCase,
        downloadAttachmentUseCase = downloadAttachmentUseCase,
        cancelAttachmentDownloadUseCase = cancelAttachmentDownloadUseCase,
        cancelAttachmentSendUseCase = cancelAttachmentSendUseCase,
    )

    /** Where the search scan runs; the main dispatcher in tests, which cannot wait for a real thread. */
    internal var searchDispatcher: CoroutineDispatcher by search::searchDispatcher
    internal var readDispatcher: CoroutineDispatcher by attachments::readDispatcher

    /** False while the chat is stopped: nothing is marked read then. */
    private var screenVisible = true

    /** True once the database has shown this chat's conversation, so a later null is a deletion. */
    private var conversationSeen = false

    init {
        observeTorForAllUseCase().onEach { on -> _uiState.update { it.copy(torForAll = on) } }.launchIn(viewModelScope)
        viewModelScope.launch {
            if (conversationId.isNotEmpty()) {
                observeChatData()
            } else {
                handleError(IllegalArgumentException("Conversation ID is required"))
            }
        }

        if (conversationId.isNotEmpty()) {
            conversationActions.observeGroupMembers()
            attachments.observeWhistleAttachmentSupport()
            observeWhistleLink()
            attachments.observeAttachmentSendFailures()
            voice.observeVoiceRecording()
        }

        // The composer is read-only while the mediator refuses this build
        viewModelScope.launch {
            observeUpdateRequiredUseCase().collect { required ->
                _uiState.update { it.copy(updateRequired = required != null) }
            }
        }

        // Map message sending state changes into UI state reactively
        composer.observeSendingState()
        composer.observeTyping()
    }

    /**
     * A whistle thread on screen holds its link open for as long as it is there, and shows why a
     * message waits (Tor not ready, a busy newsroom). Any other thread holds only the link of its mailbox, if it has one.
     */
    private fun observeWhistleLink() {
        viewModelScope.launch {
            _uiState.map { it.isWhistle }.distinctUntilChanged().collectLatest { whistle ->
                if (!whistle) {
                    _uiState.update { it.copy(whistleNotice = null) }
                    // A chat on a mailbox holds that mailbox's link; any other chat has none to hold
                    whistleThreadLinkUseCase.pinChat(conversationId)
                    try {
                        awaitCancellation()
                    } finally {
                        whistleThreadLinkUseCase.unpinChat(conversationId)
                    }
                }
                whistleThreadLinkUseCase.pin(conversationId)
                try {
                    whistleThreadLinkUseCase.notice(conversationId).collect { notice ->
                        _uiState.update { it.copy(whistleNotice = notice) }
                    }
                } finally {
                    whistleThreadLinkUseCase.unpin(conversationId)
                }
            }
        }
    }

    /**
     * Observe conversation and messages data with lifecycle awareness
     * Uses stateIn() to automatically cancel when no longer observed
     */
    private suspend fun observeChatData() {
        _uiState.value = _uiState.value.copy(
            isLoadingConversation = true,
            isLoadingMessages = true,
        )

        try {
            val conversationFlow = getConversationByIdUseCase(conversationId)
            val messagesFlow = getChatMessagesUseCase(conversationId, chatWindow.limit)

            // Combine both flows with lifecycle-aware collection
            combine(conversationFlow, messagesFlow) { conversation, window ->
                Pair(conversation, window)
            }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5000),
                    initialValue = INITIAL_CHAT_DATA,
                )
                .collect { data ->
                    val (conversation, window) = data
                    val messages = window.messages
                    // The other side deleted the chat under us: a real answer of null after a real one, not the
                    // placeholder a restart of this collection starts with
                    if (data !== INITIAL_CHAT_DATA) {
                        if (conversation == null && conversationSeen) {
                            conversationSeen = false
                            conversationActions.onConversationGone()
                        } else if (conversation != null) {
                            conversationSeen = true
                        }
                    }
                    if (conversation != null) composer.openDraft(conversation)
                    _uiState.update {
                        it.copy(
                            conversation = conversation,
                            messages = messages,
                            hasOlderMessages = window.hasOlder,
                            // A page has landed once the window is as long as asked, or the history ended
                            isLoadingOlder = it.isLoadingOlder && window.hasOlder && messages.size < chatWindow.limit.value,
                            isLoadingConversation = false,
                            isLoadingMessages = false,
                            error = null,
                        )
                    }

                    chatWindow.refreshQuotedOriginals(messages)
                    composer.leaveEditIfGone(messages, conversation)
                    search.onMessagesChanged(messages)

                    // Mark messages as read when entering chat
                    if (conversation != null) {
                        if (messages.isNotEmpty()) unread.captureOnce(conversation, messages, window.hasOlder)
                        markUnreadMessagesAsRead(messages)
                    }
                }
        } catch (e: CancellationException) {
            // Expected when navigating away - don't show error banner
            Logger.d(TAG, "Chat data observation cancelled (navigation)")
            throw e // Re-throw to properly cancel the coroutine
        } catch (e: Exception) {
            _uiState.value = _uiState.value.copy(
                isLoadingConversation = false,
                isLoadingMessages = false,
                isLoadingOlder = false,
                // Generic copy: Room's text can quote SQL, ids and content
                error = R.string.error_unknown_error,
            )
            // Don't show global banner for chat loading errors - show in-screen error instead
            Logger.e(TAG, "Failed to load chat data: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Marks the other side's messages read now that the user is looking at them.
     *
     * `Message.senderId` is a **DID**, so the only thing it can be compared against is our own DID
     * in this conversation. Comparing it against `User.id`, a local `user_<timestamp>`
     * that matches no DID at all, would keep everything and flip every message we had ever
     * sent to READ the moment the chat opened.
     *
     * Messages already marked read are skipped too: this runs on every emission of the messages
     * flow, and re-writing the whole history on each new arrival is pure churn.
     */
    private fun markUnreadMessagesAsRead(messages: List<Message>) {
        // Without our DID there is no way to tell our messages from theirs, and marking the wrong
        // ones is the bug this guard exists to prevent. Skip until the conversation has loaded.
        val ownDid = _uiState.value.currentUserDid ?: return
        if (!screenVisible) return

        val unreadMessageIds = messages
            .filter { it.senderId != ownDid && it.status != MessageStatus.READ }
            .map { it.id }

        // The window holds the newest messages only. Opening the chat marks the whole conversation
        // read, as it did when the chat held all of it, so older unread messages count too.
        // The conversation's count says more is unread than the window shows
        val state = _uiState.value
        val unreadCount = state.conversation?.unreadCount ?: 0
        val wholeConversation = state.hasOlderMessages && unreadCount > unreadMessageIds.size
        // A chat the user marked unread by hand is read by opening it: marking the conversation read clears that mark. One that is empty
        // here may hold unread messages on another device, which nobody has seen
        val markedUnread = state.conversation?.markedUnread == true && messages.isNotEmpty()
        // A count with no unread message behind it is counted again: marking no messages does that, and tells no other device
        if (unreadMessageIds.isEmpty() && !wholeConversation && !markedUnread && unreadCount == 0) return

        launchWithErrorHandling(showGlobalBanner = false) {
            markMessagesAsReadUseCase(
                MarkMessagesAsReadParams(
                    conversationId = conversationId,
                    messageIds = unreadMessageIds,
                    wholeConversation = wholeConversation || markedUnread,
                ),
            )
        }
    }

    /**
     * Navigate back to previous screen
     */
    fun navigateBack() {
        navigationHandler.navigateUp()
    }

    fun startReply(messageId: String) = composer.startReply(messageId)
    fun startEdit(messageId: String) = composer.startEdit(messageId)
    fun cancelEdit() = composer.cancelEdit()
    fun cancelReply() = composer.cancelReply()
    fun onMentionPicked(did: String, name: String) = composer.onMentionPicked(did, name)
    fun updateMessageInput(text: String) = composer.updateMessageInput(text)

    /** The composer field, which the screen types into. */
    val inputField: TextFieldState get() = chat.input
    fun sendMessage() = composer.sendMessage()
    fun scheduleDraft(at: Long) = composer.scheduleDraft(at)
    fun dismissLinkPreview() = links.dismiss()

    fun onWhistleWarningConfirmed() = attachments.onWhistleWarningConfirmed()
    fun onWhistleWarningDismissed() = attachments.onWhistleWarningDismissed()
    fun onKeepOriginalNameChanged(keep: Boolean) = attachments.onKeepOriginalNameChanged(keep)
    fun onAttachClicked() = attachments.onAttachClicked()
    fun onAttachSheetDismissed() = attachments.onAttachSheetDismissed()
    fun onCameraRequested() = attachments.onCameraRequested()
    fun onCameraClosed() = attachments.onCameraClosed()
    fun onEditPhoto(item: PendingAttachment) = attachments.onEditPhoto(item)
    fun onEditPhotoClosed() = attachments.onEditPhotoClosed()
    fun onPhotoEdited(sourceUri: String, editedUri: String) = attachments.onPhotoEdited(sourceUri, editedUri)
    fun onPhotoCaptured(jpeg: ByteArray, rotationDegrees: Int) = attachments.onPhotoCaptured(jpeg, rotationDegrees)
    suspend fun newCameraVideo() = attachments.newCameraVideo()
    fun onCameraVideoRecorded(sourceUri: String) = attachments.onCameraVideoRecorded(sourceUri)
    fun onCameraVideoDiscarded(sourceUri: String) = attachments.onCameraVideoDiscarded(sourceUri)
    fun onPhotosPicked(uris: List<String>) = attachments.onPhotosPicked(uris)

    /** Images pasted, or dropped on the window as image data, which a chat this linked device cannot write in yet takes none of. */
    fun onImagesReceived(read: () -> List<ReceivedImage?>) = whenSetUp({ attachments.onImagesReceived(read) })
    fun onDocumentsPicked(uris: List<String>) = attachments.onDocumentsPicked(uris)
    fun onSharedIn(content: SharedContent) = onShareClaimed(content, handBack = {})

    /**
     * A share for this chat, picked for it or dropped on its window. A chat this linked device cannot write in yet takes none of it, so
     * no stored draft is touched: [handBack] leaves the share to be placed elsewhere, and the person is told why.
     */
    fun onShareClaimed(content: SharedContent, handBack: () -> Unit) = whenSetUp({ attachments.onSharedIn(content) }, handBack)

    private fun whenSetUp(take: () -> Unit, otherwise: () -> Unit = {}) {
        launchWithErrorHandling {
            val setup = observeChatSetupUseCase(conversationId).first()
            if (setup == null) return@launchWithErrorHandling take()
            otherwise()
            chat.showMessage(setup.line)
        }
    }
    fun onRemoveAttachment(item: PendingAttachment) = attachments.onRemoveAttachment(item)
    fun onSendAsFileChanged(item: PendingAttachment, sendAsFile: Boolean) = attachments.onSendAsFileChanged(item, sendAsFile)

    /** The recording's time and levels, for the strip alone. */
    val voiceMeter: StateFlow<VoiceMeter> get() = voice.meter

    fun onVoiceRecordPressed() = voice.onVoiceRecordPressed()
    fun onVoiceRecordReleased() = voice.onVoiceRecordReleased()
    fun onVoiceRecordCancelled() = voice.onVoiceRecordCancelled()
    fun onVoiceRecordLocked() = voice.onVoiceRecordLocked()
    fun onVoiceRecordSent() = voice.onVoiceRecordSent()
    fun onVoicePauseToggled() = voice.onVoicePauseToggled()
    fun onVoiceDraftPlay() = voice.onVoiceDraftPlay()
    fun onVoiceDraftSeek(fraction: Float) = voice.onVoiceDraftSeek(fraction)
    fun onRemoveVoiceNote() = voice.onRemoveVoiceNote()

    fun onHeaderClicked() = conversationActions.onHeaderClicked()
    fun onMembersSheetDismissed() = conversationActions.onMembersSheetDismissed()
    fun onAddMembersClicked() = conversationActions.onAddMembersClicked()
    fun onMoreOptions() = conversationActions.onMoreOptions()
    fun onChatMenuDismissed() = conversationActions.onChatMenuDismissed()
    fun onChatSetupRequested() = conversationActions.onChatSetupRequested()
    fun onChatSetupClosed() = conversationActions.onChatSetupClosed()
    fun onChatSetupAccepted() = conversationActions.onChatSetupAccepted()
    fun onChatMenuActionClicked(action: ChatMenuAction) = conversationActions.onChatMenuActionClicked(action)
    fun onMediaClicked() = conversationActions.onMediaClicked()
    fun onTimerSheetRequested() = conversationActions.onTimerSheetRequested()
    fun onTimerSheetDismissed() = conversationActions.onTimerSheetDismissed()
    fun onTimerOptionChosen(secs: Int) = conversationActions.onTimerOptionChosen(secs)
    fun onMuteSheetDismissed() = conversationActions.onMuteSheetDismissed()
    fun onMuteChosen(duration: MuteDuration) = conversationActions.onMuteChosen(duration)
    fun onViewOnceChanged(viewOnce: Boolean) = conversationActions.onViewOnceChanged(viewOnce)
    fun onCloseWhistleClicked() = conversationActions.onCloseWhistleClicked()
    fun onCloseWhistleDismissed() = conversationActions.onCloseWhistleDismissed()
    fun onCloseWhistleConfirmed() = conversationActions.onCloseWhistleConfirmed()
    fun onLeaveGroupClicked() = conversationActions.onLeaveGroupClicked()
    fun onLeaveGroupDismissed() = conversationActions.onLeaveGroupDismissed()
    fun onLeaveGroupConfirmed() = conversationActions.onLeaveGroupConfirmed()
    fun onSuccessorChosen(memberGroupDid: String) = conversationActions.onSuccessorChosen(memberGroupDid)
    fun onNewGroupWithSameMembers() = conversationActions.onNewGroupWithSameMembers()
    fun onRemoveMemberClicked(memberGroupDid: String) = conversationActions.onRemoveMemberClicked(memberGroupDid)
    fun onRemoveMemberDismissed() = conversationActions.onRemoveMemberDismissed()
    fun onRenameGroup(name: String) = conversationActions.onRenameGroup(name)

    /** The creator picked a photo for the group's picture, or null to remove it. */
    fun onGroupPictureChosen(uri: String?) = conversationActions.onGroupPictureChosen(uri)
    fun onRemoveMemberConfirmed() = conversationActions.onRemoveMemberConfirmed()
    fun onDeleteConfirmationDismissed() = conversationActions.onDeleteConfirmationDismissed()
    fun onDeleteConfirmed(alsoOnOtherSide: Boolean) = conversationActions.onDeleteConfirmed(alsoOnOtherSide)
    fun onDeleteUnreachableDismissed() = conversationActions.onDeleteUnreachableDismissed()

    fun onSearchStarted() = search.onSearchStarted()
    fun onSearchQueryChanged(query: String) = search.onSearchQueryChanged(query)
    fun onSearchOlder() = search.onSearchOlder()
    fun onSearchNewer() = search.onSearchNewer()
    fun onSearchClosed() = search.onSearchClosed()

    fun setScrollToMessage(messageId: String) = chatWindow.setScrollToMessage(messageId)
    fun jumpToMessage(messageId: String) = chatWindow.jumpToMessage(messageId)
    fun jumpToRef(ref: MessageRef) = chatWindow.jumpToRef(ref)
    fun loadOlder() = chatWindow.loadOlder()
    fun onAtLatest() = chatWindow.onAtLatest()
    fun clearScrollToMessage() = chatWindow.clearScrollToMessage()

    fun onRetryMessage(messageId: String) = messageActions.onRetryMessage(messageId)
    fun onAttachmentAction(item: AttachmentUi, action: AttachmentAction) = messageActions.onAttachmentAction(item, action)
    fun onVoiceSeek(item: AttachmentUi, fraction: Float) = messageActions.onVoiceSeek(item, fraction)
    fun onVoiceSpeedCycle() = messageActions.onVoiceSpeedCycle()
    fun onViewOnceOpen(attachmentId: String) = messageActions.onViewOnceOpen(attachmentId)

    /**
     * The chat left the foreground (`ON_STOP`). There is no microphone foreground service for voice
     * notes, so a recording stops here, and its note is kept like one let go.
     */
    fun onScreenStopped() {
        screenVisible = false
        voice.onVoiceRecordReleased()
    }

    /**
     * The chat is on screen again (`ON_START`). What arrived while it was not is marked read now,
     * since a disappearing-messages timer starts at the read and must not start unseen.
     */
    fun onScreenStarted() {
        screenVisible = true
        val state = _uiState.value
        if (state.conversation != null) markUnreadMessagesAsRead(state.messages)
    }

    /**
     * Retry loading chat data if failed
     */
    fun retryLoading() {
        viewModelScope.launch {
            observeChatData()
        }
    }

    /**
     * Clear error state
     */
    fun clearChatError() {
        _uiState.value = _uiState.value.copy(error = null)
        clearError() // Call parent's clearError method
    }

    /**
     * Cleanup when ViewModel is destroyed. viewModelScope is cancelled by the parent class. The
     * selection goes with the screen, so a camera frame it still holds leaves memory here rather
     * than waiting for the app lock; the voice note playing in this chat, if any, is closed here,
     * since nothing else holds its player once the screen is gone; the pending voice note is
     * discarded, and a recording this screen started is ended and deleted. Public so a test can
     * leave the screen.
     */
    public override fun onCleared() {
        super.onCleared()
        composer.flushDraft()
        attachments.onCleared()
        voicePlayback.stop()
        voice.onCleared()
    }
}
