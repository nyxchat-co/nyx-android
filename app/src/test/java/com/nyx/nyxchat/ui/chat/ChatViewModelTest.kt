package com.nyx.nyxchat.ui.chat

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.Player
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentSendUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CloseAttachmentPlayerUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DiscardVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentParams
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.GetPlaybackSpeedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.HasSentWhistleImageUseCase
import com.nyx.nyxchat.domain.attachment.usecase.KeepCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.KeepCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveAttachmentSendFailuresUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ObserveWhistleAttachmentSupportUseCase
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerParams
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetPlaybackSpeedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetVoiceRecordingPausedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StopVoiceRecordingUseCase
import com.nyx.nyxchat.domain.chat.EditOutcome
import com.nyx.nyxchat.domain.chat.usecase.ChatDraft
import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.chat.usecase.MarkMessagesAsReadParams
import com.nyx.nyxchat.domain.chat.usecase.MarkMessagesAsReadUseCase
import com.nyx.nyxchat.domain.chat.usecase.SendMessageParams
import com.nyx.nyxchat.domain.chat.usecase.SendMessageUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationMutedUseCase
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.ChatSetups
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
import com.nyx.nyxchat.domain.message.usecase.ResendMessageUseCase
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.MessageWindow
import com.nyx.nyxchat.domain.model.MuteDuration
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.model.SearchableMessage
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetGroupPictureUseCase
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.chat.components.line
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.util.LogCapture
import com.nyx.nyxchat.util.withDatePattern
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for ChatViewModel - INDIVIDUAL CHAT FUNCTIONALITY
 *
 * Tests focus on UI BUSINESS LOGIC for individual chat screen:
 * 1. Conversation loading and display
 * 2. Message retrieval and real-time updates
 * 3. Message sending and status handling
 * 4. Message input management
 * 5. Navigation actions (back, phone, options)
 * 6. Loading states and error handling
 * 7. Read receipt management
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    @Mock
    private lateinit var getChatMessagesUseCase: GetChatMessagesUseCase

    @Mock
    private lateinit var getConversationByIdUseCase: GetConversationByIdUseCase

    @Mock
    private lateinit var sendMessageUseCase: SendMessageUseCase

    @Mock
    private lateinit var markMessagesAsReadUseCase: MarkMessagesAsReadUseCase

    @Mock
    private lateinit var getGroupMembersUseCase: GetGroupMembersUseCase

    @Mock
    private lateinit var getGroupSendersUseCase: GetGroupSendersUseCase

    @Mock
    private lateinit var deleteConversationUseCase: DeleteConversationUseCase
    private val globalModalManager: GlobalModalManager = mock()

    @Mock
    private lateinit var setConversationMutedUseCase: SetConversationMutedUseCase

    @Mock
    private lateinit var navigationHandler: NavigationHandler

    @Mock
    private lateinit var resendMessageUseCase: ResendMessageUseCase

    @Mock
    private lateinit var closeWhistleUseCase: CloseWhistleUseCase

    @Mock
    private lateinit var leaveGroupUseCase: LeaveGroupUseCase
    private val removeGroupMemberUseCase: RemoveGroupMemberUseCase = mock()
    private val renameGroupUseCase: RenameGroupUseCase = mock()
    private val setGroupPictureUseCase: SetGroupPictureUseCase = mock()
    private val profilePictures: ProfilePictureRepository = mock { on { observeOwn() } doReturn flowOf(null) }
    private val observeGroupAdminUseCase: ObserveGroupAdminUseCase = mock()
    private val newConversationRoutes: NewConversationRoutes = mock()
    private val getGroupsWeWereRemovedFromUseCase: GetGroupsWeWereRemovedFromUseCase = mock()

    // What the repository says about the group: whether we created it, and the groups whose
    // creator removed us
    private val groupAdmin = MutableStateFlow(GroupAdmin())
    private val groupsWeWereRemovedFrom = MutableStateFlow<Set<String>>(emptySet())

    @Mock
    private val sendAttachmentsUseCase: SendAttachmentsUseCase = mock()
    private val observeWhistleAttachmentSupportUseCase: ObserveWhistleAttachmentSupportUseCase = mock()
    private val hasSentWhistleImageUseCase: HasSentWhistleImageUseCase = mock()
    private val classifyPickedAttachmentsUseCase: ClassifyPickedAttachmentsUseCase = mock()
    private val keepCapturedPhotoUseCase: KeepCapturedPhotoUseCase = mock()
    private val discardCapturedPhotoUseCase: DiscardCapturedPhotoUseCase = mock()
    private val startCameraVideoUseCase: StartCameraVideoUseCase = mock()
    private val keepCameraVideoUseCase: KeepCameraVideoUseCase = mock()
    private val discardCameraVideoUseCase: DiscardCameraVideoUseCase = mock()
    private val downloadAttachmentUseCase: DownloadAttachmentUseCase = mock()
    private val cancelAttachmentSendUseCase: CancelAttachmentSendUseCase = mock()
    private val cancelAttachmentDownloadUseCase: CancelAttachmentDownloadUseCase = mock()
    private val exportAttachmentUseCase: ExportAttachmentUseCase = mock()
    private val exportHandoverContracts = ExportHandoverContracts(handover = mock())
    private val observeAttachmentSendFailuresUseCase: ObserveAttachmentSendFailuresUseCase = mock()
    private val openAttachmentPlayerUseCase: OpenAttachmentPlayerUseCase = mock()
    private val closeAttachmentPlayerUseCase: CloseAttachmentPlayerUseCase = mock()
    private val getPlaybackSpeedUseCase: GetPlaybackSpeedUseCase = mock()
    private val setPlaybackSpeedUseCase: SetPlaybackSpeedUseCase = mock()
    private val observeVoiceRecordingUseCase: ObserveVoiceRecordingUseCase = mock { on { invoke() } doReturn emptyFlow() }
    private val startVoiceRecordingUseCase: StartVoiceRecordingUseCase = mock()
    private val stopVoiceRecordingUseCase: StopVoiceRecordingUseCase = mock()
    private val discardVoiceRecordingUseCase: DiscardVoiceRecordingUseCase = mock()
    private val setVoiceRecordingPausedUseCase: SetVoiceRecordingPausedUseCase = mock()
    private val buildLinkPreviewUseCase: BuildLinkPreviewUseCase = mock()
    private val getIncognitoKeyboardEnabledUseCase: GetIncognitoKeyboardEnabledUseCase = mock()
    private val updateRequired = MutableStateFlow<UpdateRequired?>(null)
    private val observeUpdateRequiredUseCase: ObserveUpdateRequiredUseCase = mock { on { invoke() } doReturn updateRequired }
    private val setChatTimerUseCase: com.nyx.nyxchat.domain.control.usecase.SetChatTimerUseCase = mock()
    private val editMessageUseCase: com.nyx.nyxchat.domain.chat.usecase.EditMessageUseCase = mock()
    private val scheduleMessageUseCase: com.nyx.nyxchat.domain.message.schedule.ScheduleMessageUseCase = mock()
    private val saveDraftUseCase: com.nyx.nyxchat.domain.chat.usecase.SaveDraftUseCase = mock()

    @Mock
    private lateinit var errorHandler: ErrorHandler

    private lateinit var chatViewModel: ChatViewModel
    private val chatSetup = kotlinx.coroutines.flow.MutableStateFlow<ChatSetup?>(null)

    /** The on request setup of a linked device, over [chatSetup]: nothing is offered until a test says so. */
    private class Setups(private val setup: kotlinx.coroutines.flow.Flow<ChatSetup?>) : ChatSetups {
        var isOffered = false
        var isAnswered = true

        /** The words that were closed, as the chat and whether it was the offer. */
        val shownWords = mutableSetOf<Pair<String, Boolean>>()
        val asked = mutableListOf<String>()
        var answer = kotlinx.coroutines.CompletableDeferred(true)

        override fun observe(conversationId: String) = setup

        override suspend fun offersAsk() = isOffered

        override suspend fun ask(conversationId: String): Boolean {
            asked += conversationId
            return answer.await()
        }

        override suspend fun isShown(conversationId: String, offer: Boolean) = conversationId to offer in shownWords

        override suspend fun shown(conversationId: String, offer: Boolean) {
            shownWords += conversationId to offer
        }
    }

    private val setups = Setups(chatSetup)
    private val testDispatcher = StandardTestDispatcher()
    private val conversationId = "test_conversation_123"

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(testDispatcher)

        runBlocking {
            // Default chat data. The shared ViewModel below starts observing these flows as soon as
            // it is constructed, so they have to be stubbed before construction - stubbing them
            // inside a test body happens too late for the shared instance.
            whenever(getConversationByIdUseCase(any())).thenReturn(flowOf(createTestConversation()))
            whenever(getChatMessagesUseCase(any(), any())).thenReturn(windowFlowOf(emptyList()))
        }
        // Empty for one-to-one chats; the ViewModel subscribes regardless of conversation type.
        whenever(getGroupMembersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(getGroupSendersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(observeGroupAdminUseCase(any())).thenReturn(groupAdmin)
        whenever(getGroupsWeWereRemovedFromUseCase()).thenReturn(groupsWeWereRemovedFrom)
        // Nothing stored for any peer: the attach control waits, which these tests do not look at.
        // No attachment message of this process has failed, until a test says one has
        whenever(observeAttachmentSendFailuresUseCase()).thenReturn(flowOf(emptyMap()))

        chatViewModel = createViewModel()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * A ViewModel wired to the mocks above.
     *
     * Construction starts observing immediately, so whatever a test needs the conversation and
     * message flows to emit has to be stubbed before this is called.
     */
    private fun createViewModel(id: String = conversationId): ChatViewModel = ChatViewModel(
        getChatMessagesUseCase,
        getConversationByIdUseCase,
        sendMessageUseCase,
        markMessagesAsReadUseCase,
        getGroupMembersUseCase,
        getGroupSendersUseCase,
        deleteConversationUseCase,
        globalModalManager,
        setConversationMutedUseCase,
        resendMessageUseCase,
        closeWhistleUseCase,
        idleWhistleLinks(),
        leaveGroupUseCase,
        removeGroupMemberUseCase,
        renameGroupUseCase,
        setGroupPictureUseCase,
        profilePictures,
        observeGroupAdminUseCase,
        newConversationRoutes,
        getGroupsWeWereRemovedFromUseCase,
        ObserveChatSetupUseCase(setups),
        sendAttachmentsUseCase,
        observeWhistleAttachmentSupportUseCase,
        hasSentWhistleImageUseCase,
        classifyPickedAttachmentsUseCase,
        keepCapturedPhotoUseCase,
        discardCapturedPhotoUseCase,
        startCameraVideoUseCase,
        keepCameraVideoUseCase,
        discardCameraVideoUseCase,
        downloadAttachmentUseCase,
        cancelAttachmentSendUseCase,
        cancelAttachmentDownloadUseCase,
        exportAttachmentUseCase,
        exportHandoverContracts,
        observeAttachmentSendFailuresUseCase,
        Media3VoicePlayback(openAttachmentPlayerUseCase, closeAttachmentPlayerUseCase),
        getPlaybackSpeedUseCase,
        setPlaybackSpeedUseCase,
        observeVoiceRecordingUseCase,
        startVoiceRecordingUseCase,
        stopVoiceRecordingUseCase,
        discardVoiceRecordingUseCase,
        setVoiceRecordingPausedUseCase,
        buildLinkPreviewUseCase,
        getIncognitoKeyboardEnabledUseCase,
        ObserveTorForAllUseCase(mock<com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository> { on { torForAll } doReturn flowOf(false) }),
        observeUpdateRequiredUseCase,
        setChatTimerUseCase,
        editMessageUseCase,
        scheduleMessageUseCase,
        saveDraftUseCase,
        navigationHandler,
        savedStateHandle = SavedStateHandle(mapOf("conversationId" to id)),
    ).apply {
        globalErrorHandler = errorHandler
        // The scan runs on the test scheduler, which advanceUntilIdle can wait for
        searchDispatcher = testDispatcher
        readDispatcher = testDispatcher
    }

    @Test
    fun `successful conversation and messages loading updates state correctly`() = runTest {
        // Given - Mock conversation and messages
        val mockConversation = createTestConversation()
        val mockMessages = createTestMessages()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(mockConversation))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(mockMessages))

        val testViewModel = createViewModel()

        // When - ViewModel initializes and loads data
        advanceUntilIdle()
        val state = testViewModel.uiState.first()

        // Then - State should be updated with loaded data
        assertNotNull("Should have conversation", state.conversation)
        assertEquals("Should have correct conversation", mockConversation.id, state.conversation?.id)
        assertEquals("Should have messages", 2, state.messages.size)
        assertFalse("Should not be loading conversation", state.isLoadingConversation)
        assertFalse("Should not be loading messages", state.isLoadingMessages)
        assertTrue("Should be ready", state.isReady)
        assertNull("Should have no error", state.error)
    }

    @Test
    fun `message input updates correctly`() = runTest {
        // Given - Initial state
        var state = chatViewModel.uiState.first()
        assertEquals("Initial input should be empty", "", state.messageInput)

        // When - User types message
        val testMessage = "Hello, this is a test message!"
        chatViewModel.updateMessageInput(testMessage)
        state = chatViewModel.uiState.first()

        // Then - Input should be updated
        assertEquals("Should update message input", testMessage, state.messageInput)
    }

    @Test
    fun `send message clears input and calls use case`() = runTest {
        // Given - Loaded conversation (sending needs the current user's pairwise DID) and input
        advanceUntilIdle()
        val messageContent = "Test message to send"
        chatViewModel.updateMessageInput(messageContent)
        val sentMessage = createTestMessage(messageContent)
        whenever(sendMessageUseCase(any())).thenReturn(sentMessage)

        // When - Send message
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then - Input cleared and use case called
        val state = chatViewModel.uiState.first()
        assertEquals("Should clear message input", "", state.messageInput)
        verify(sendMessageUseCase).invoke(any())
    }

    @Test
    fun `schedule draft stores a scheduled message for the time and sends nothing now`() = runTest {
        // Given - a loaded chat and a draft
        advanceUntilIdle()
        chatViewModel.updateMessageInput("Good morning")
        whenever(scheduleMessageUseCase(any())).thenReturn(createTestMessage("Good morning"))
        val at = System.currentTimeMillis() + 3_600_000

        // When
        chatViewModel.scheduleDraft(at)
        advanceUntilIdle()

        // Then - the draft is cleared, the use case got the time and the text, and the send path was not touched
        assertEquals("", chatViewModel.uiState.value.messageInput)
        val params = argumentCaptor<com.nyx.nyxchat.domain.message.schedule.ScheduleMessageParams>()
        verify(scheduleMessageUseCase).invoke(params.capture())
        assertEquals(at, params.firstValue.at)
        assertEquals("Good morning", params.firstValue.content)
        verify(sendMessageUseCase, never()).invoke(any())
    }

    @Test
    fun `schedule draft refuses a time that is not ahead, keeps the draft and says so`() = runTest {
        advanceUntilIdle()
        chatViewModel.updateMessageInput("Good morning")
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { chatViewModel.transientMessages.collect { told += it } }

        chatViewModel.scheduleDraft(System.currentTimeMillis() - 1_000)
        advanceUntilIdle()

        assertEquals(listOf(R.string.schedule_past_time), told)
        assertEquals("Good morning", chatViewModel.uiState.value.messageInput)
        verify(scheduleMessageUseCase, never()).invoke(any())
        collector.cancel()
    }

    @Test
    fun `schedule draft brings the draft back when the use case refuses`() = runTest {
        advanceUntilIdle()
        chatViewModel.updateMessageInput("Good morning")
        whenever(scheduleMessageUseCase(any())).thenAnswer { throw com.nyx.nyxchat.domain.model.AppError.ValidationError("no", field = "conversation") }
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { chatViewModel.transientMessages.collect { told += it } }

        chatViewModel.scheduleDraft(System.currentTimeMillis() + 3_600_000)
        advanceUntilIdle()

        assertEquals("Good morning", chatViewModel.uiState.value.messageInput)
        assertEquals(listOf(R.string.schedule_error_not_scheduled), told)
        collector.cancel()
    }

    @Test
    fun `schedule draft ignores an empty draft`() = runTest {
        advanceUntilIdle()

        chatViewModel.scheduleDraft(System.currentTimeMillis() + 3_600_000)
        advanceUntilIdle()

        verify(scheduleMessageUseCase, never()).invoke(any())
    }

    @Test
    fun `the composer is read-only while the mediator refuses this build, and sends nothing`() = runTest {
        // Given - a loaded chat with a draft, whose mediator then refuses the build
        advanceUntilIdle()
        assertFalse(chatViewModel.uiState.value.updateRequired)
        assertTrue(chatViewModel.uiState.value.canSendMessage)
        chatViewModel.updateMessageInput("Written before the refusal")
        updateRequired.value = UpdateRequired(minClient = 57)
        advanceUntilIdle()

        // Then - the composer is off, and a send that reaches the ViewModel anyway goes nowhere
        assertTrue(chatViewModel.uiState.value.updateRequired)
        assertFalse(chatViewModel.uiState.value.canSendMessage)
        assertTrue(chatViewModel.uiState.value.showsComposer)
        chatViewModel.sendMessage()
        advanceUntilIdle()
        verify(sendMessageUseCase, never()).invoke(any())
        assertEquals("the draft stays", "Written before the refusal", chatViewModel.uiState.value.messageInput)
    }

    @Test
    fun `the composer takes input again once the mediator takes the build`() = runTest {
        advanceUntilIdle()
        updateRequired.value = UpdateRequired(minClient = null)
        advanceUntilIdle()
        assertFalse(chatViewModel.uiState.value.canSendMessage)

        updateRequired.value = null
        advanceUntilIdle()

        assertFalse(chatViewModel.uiState.value.updateRequired)
        assertTrue(chatViewModel.uiState.value.canSendMessage)
    }

    @Test
    fun `send empty message is ignored`() = runTest {
        // Given - Empty message input
        chatViewModel.updateMessageInput("")

        // When - Try to send empty message
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then - Use case not called
        verify(sendMessageUseCase, org.mockito.Mockito.never()).invoke(any())
    }

    @Test
    fun `send whitespace-only message is ignored`() = runTest {
        // Given - Whitespace-only message input
        chatViewModel.updateMessageInput("   \n  \t  ")

        // When - Try to send whitespace message
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then - Use case not called (trimmed content is empty)
        verify(sendMessageUseCase, org.mockito.Mockito.never()).invoke(any())
    }

    // U+0000 and the whistle thread limit (docs/protocols/whistles.md, "Messages, receipts and the ratchet")
    //
    // Every send test below waits for the conversation to load first. Without it sendMessage stops
    // at "conversation not loaded" and never reaches the use case, so a missing guard would pass.

    @Test
    fun `send a message made only of U+0000 is ignored`() = runTest {
        // Given
        advanceUntilIdle()
        chatViewModel.updateMessageInput("\u0000\u0000")

        // When
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then - it would leave as an empty body, so nothing is sent and nothing is cleared
        verify(sendMessageUseCase, never()).invoke(any())
        assertEquals("\u0000\u0000", chatViewModel.uiState.first().messageInput)
    }

    @Test
    fun `send a message of U+0000 and whitespace is ignored`() = runTest {
        // Given
        advanceUntilIdle()
        chatViewModel.updateMessageInput("\u0000 \n\t\u0000")

        // When
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then
        verify(sendMessageUseCase, never()).invoke(any())
        assertEquals("\u0000 \n\t\u0000", chatViewModel.uiState.first().messageInput)
    }

    @Test
    fun `send keeps the stored text as typed, U+0000 included`() = runTest {
        // Given - the repository removes U+0000 only when it packs the body
        advanceUntilIdle()
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage("a\u0000b"))
        chatViewModel.updateMessageInput("  a\u0000b  ")

        // When
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then
        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertEquals("a\u0000b", params.firstValue.content)
    }

    @Test
    fun `the composer asks for no incognito keyboard until the setting is on`() = runTest {
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.incognitoKeyboard)
    }

    @Test
    fun `the composer asks for the incognito keyboard when the setting was on as the chat opened`() = runTest {
        whenever(getIncognitoKeyboardEnabledUseCase()).thenReturn(true)
        val vm = createViewModel()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.incognitoKeyboard)
    }

    @Test
    fun `a whistle thread never starts a link preview fetch, however long the draft waits`() = runTest {
        val testViewModel = whistleViewModel()
        advanceUntilIdle()

        testViewModel.updateMessageInput("see https://example.org/a")
        advanceTimeBy(LinkPreviewLoader.LINK_PREVIEW_DEBOUNCE_MS * 3)
        advanceUntilIdle()

        verify(buildLinkPreviewUseCase, never()).invoke(any())
        assertEquals(null, testViewModel.uiState.first().linkPreviewDraft)
    }

    @Test
    fun `a chat builds the preview of a link once typing pauses, and a removed link drops it`() = runTest {
        val preview = LinkPreview("https://example.org/a", "Example")
        whenever(buildLinkPreviewUseCase(any())).thenReturn(preview)
        val testViewModel = createViewModel()
        advanceUntilIdle()

        testViewModel.updateMessageInput("see https://example.org/a")
        advanceTimeBy(LinkPreviewLoader.LINK_PREVIEW_DEBOUNCE_MS - 1)
        verify(buildLinkPreviewUseCase, never()).invoke(any())
        advanceUntilIdle()

        verify(buildLinkPreviewUseCase).invoke(BuildLinkPreviewUseCase.Params("https://example.org/a", isWhistle = false))
        assertEquals(LinkPreviewDraft.Ready("https://example.org/a", preview), testViewModel.uiState.first().linkPreviewDraft)

        testViewModel.updateMessageInput("see nothing")
        assertEquals(null, testViewModel.uiState.first().linkPreviewDraft)
    }

    @Test
    fun `a dismissed preview stays dismissed while its link stays in the draft`() = runTest {
        whenever(buildLinkPreviewUseCase(any())).thenReturn(LinkPreview("https://example.org/a", "Example"))
        val testViewModel = createViewModel()
        advanceUntilIdle()
        testViewModel.updateMessageInput("see https://example.org/a")
        advanceUntilIdle()

        testViewModel.dismissLinkPreview()
        testViewModel.updateMessageInput("see https://example.org/a now")
        advanceUntilIdle()

        assertTrue(testViewModel.uiState.first().linkPreviewDraft is LinkPreviewDraft.Dismissed)
    }

    @Test
    fun `a whistle message over 16 000 characters is refused and the draft kept`() = runTest {
        // Given
        val testViewModel = whistleViewModel()
        advanceUntilIdle()
        val draft = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1)
        testViewModel.updateMessageInput(draft)

        // When
        testViewModel.sendMessage()
        advanceUntilIdle()

        // Then - the gateway would ACK and drop it with no receipt, so it never leaves
        verify(sendMessageUseCase, never()).invoke(any())
        val state = testViewModel.uiState.first()
        assertEquals(draft, state.messageInput)
        assertTrue(state.messageTooLong)
    }

    @Test
    fun `a whistle message of exactly 16 000 characters is sent`() = runTest {
        // Given
        val testViewModel = whistleViewModel()
        advanceUntilIdle()
        val draft = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH)
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage(draft))
        testViewModel.updateMessageInput(draft)

        // When
        testViewModel.sendMessage()
        advanceUntilIdle()

        // Then
        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertEquals(draft, params.firstValue.content)
        val state = testViewModel.uiState.first()
        assertEquals("", state.messageInput)
        assertFalse(state.messageTooLong)
    }

    @Test
    fun `U+0000 and surrounding whitespace do not count toward the whistle limit`() = runTest {
        // Given
        val testViewModel = whistleViewModel()
        advanceUntilIdle()
        val atLimit = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH)
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage(atLimit))
        testViewModel.updateMessageInput("  $atLimit\u0000\u0000  ")

        // When
        testViewModel.sendMessage()
        advanceUntilIdle()

        // Then - the row keeps the U+0000; the body that leaves is exactly at the limit
        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertEquals("$atLimit\u0000\u0000", params.firstValue.content)
        assertEquals(MessageText.MAX_WHISTLE_TEXT_LENGTH, MessageText.wireLength(params.firstValue.content))
    }

    @Test
    fun `a leading U+0000 keeps its space in the body and counts toward the whistle limit`() = runTest {
        // Given - trimming stops at the U+0000, so the space behind it leaves with the body
        val testViewModel = whistleViewModel()
        advanceUntilIdle()
        testViewModel.updateMessageInput("\u0000 ${"x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH)}")

        // When
        testViewModel.sendMessage()
        advanceUntilIdle()

        // Then
        verify(sendMessageUseCase, never()).invoke(any())
        assertTrue(testViewModel.uiState.first().messageTooLong)
    }

    @Test
    fun `a direct message is not held to the whistle limit`() = runTest {
        // Given - the default conversation is DIRECT
        advanceUntilIdle()
        val draft = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1)
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage(draft))
        chatViewModel.updateMessageInput(draft)

        // When
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then
        verify(sendMessageUseCase).invoke(any())
        val state = chatViewModel.uiState.first()
        assertEquals("", state.messageInput)
        assertFalse(state.messageTooLong)
    }

    @Test
    fun `editing the draft clears the too-long message`() = runTest {
        // Given - a refused whistle draft
        val testViewModel = whistleViewModel()
        advanceUntilIdle()
        testViewModel.updateMessageInput("x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1))
        testViewModel.sendMessage()
        advanceUntilIdle()
        assertTrue(testViewModel.uiState.first().messageTooLong)

        // When
        testViewModel.updateMessageInput("x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH))

        // Then - the message described the draft that was refused, not this one
        assertFalse(testViewModel.uiState.first().messageTooLong)
    }

    // Chat text budget (docs/protocols/attachments.md, "Limits")

    @Test
    fun `should keep the draft and say it is too long when a direct draft is over the chat budget`() = runTest {
        // Given - the default conversation is DIRECT, which shows no counter
        advanceUntilIdle()
        val toasts = toastsOf(chatViewModel)
        val draft = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES + 1)
        chatViewModel.updateMessageInput(draft)

        // When
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then - nothing is stored or sent, the draft stays with Send still offered, and the
        // existing "Message is too long" says why
        verify(sendMessageUseCase, never()).invoke(any())
        val state = chatViewModel.uiState.first()
        assertEquals(draft, state.messageInput)
        assertTrue(state.canSendDraft)
        assertNull(state.messageLimit)
        assertFalse(state.messageTooLong)
        assertEquals(listOf(R.string.error_message_too_long), toasts)
    }

    @Test
    fun `should keep the draft and say it is too long when a group draft is over the chat budget`() = runTest {
        // Given
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(groupConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()
        advanceUntilIdle()
        val toasts = toastsOf(testViewModel)
        val draft = "x" + "\n".repeat(MessageText.MAX_CHAT_TEXT_BYTES / 2) + "x"
        testViewModel.updateMessageInput(draft)

        // When
        testViewModel.sendMessage()
        advanceUntilIdle()

        // Then - the newlines fit by characters, not by the bytes they leave as
        verify(sendMessageUseCase, never()).invoke(any())
        val state = testViewModel.uiState.first()
        assertEquals(draft, state.messageInput)
        assertTrue(state.canSendDraft)
        assertEquals(listOf(R.string.error_message_too_long), toasts)
    }

    @Test
    fun `should send a direct draft at the chat budget`() = runTest {
        // Given
        advanceUntilIdle()
        val toasts = toastsOf(chatViewModel)
        val draft = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES)
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage(draft))
        chatViewModel.updateMessageInput(draft)

        // When
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then
        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertEquals(draft, params.firstValue.content)
        assertEquals("", chatViewModel.uiState.first().messageInput)
        assertTrue(toasts.isEmpty())
    }

    @Test
    fun `should measure the trimmed draft against the chat budget`() = runTest {
        // Given - the row is stored trimmed, so surrounding whitespace never leaves
        advanceUntilIdle()
        val atBudget = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES)
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage(atBudget))
        chatViewModel.updateMessageInput("\n\n  $atBudget  \n")

        // When
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then
        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertEquals(atBudget, params.firstValue.content)
    }

    @Test
    fun `should send a refused direct draft once it is edited to fit`() = runTest {
        // Given - a direct draft refused as too long
        advanceUntilIdle()
        val toasts = toastsOf(chatViewModel)
        chatViewModel.updateMessageInput("x".repeat(MessageText.MAX_CHAT_TEXT_BYTES + 1))
        chatViewModel.sendMessage()
        advanceUntilIdle()
        val fits = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES)
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage(fits))

        // When - the user shortens it and presses Send again
        chatViewModel.updateMessageInput(fits)
        chatViewModel.sendMessage()
        advanceUntilIdle()

        // Then - the refusal held nothing back, and was said once
        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertEquals(fits, params.firstValue.content)
        assertEquals(listOf(R.string.error_message_too_long), toasts)
    }

    @Test
    fun `a whistle draft over both limits gets the whistle notice and no toast`() = runTest {
        // Given - 32 769 control characters are over 16 000 characters and over the byte budget
        val testViewModel = whistleViewModel()
        advanceUntilIdle()
        val toasts = toastsOf(testViewModel)
        testViewModel.updateMessageInput("\u0001".repeat(MessageText.MAX_CHAT_TEXT_BYTES / 6 + 1))

        // When
        testViewModel.sendMessage()
        advanceUntilIdle()

        // Then - the composer's own footer gives the 16 000-character reason, as before
        verify(sendMessageUseCase, never()).invoke(any())
        val state = testViewModel.uiState.first()
        assertTrue(state.messageTooLong)
        assertEquals(MessageText.MAX_WHISTLE_TEXT_LENGTH, state.messageLimit)
        assertTrue(toasts.isEmpty())
    }

    /** Collects every one-shot message [viewModel] raises from now on, as the screen would toast them. */
    private fun TestScope.toastsOf(viewModel: ChatViewModel): List<Int> {
        val toasts = mutableListOf<Int>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.transientMessages.toList(toasts)
        }
        return toasts
    }

    /**
     * A ViewModel over a whistle in [status], ACTIVE unless a test asks otherwise. Whistles are the
     * one conversation type with a message limit.
     */
    private suspend fun whistleViewModel(status: ConversationStatus = ConversationStatus.ACTIVE): ChatViewModel {
        val whistle = createTestConversation().copy(
            name = "Nyx Demo Desk",
            type = ConversationType.WHISTLE,
            status = status,
            orgId = "org_demo",
        )
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(whistle))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        return createViewModel()
    }

    @Test
    fun `navigation back calls navigation handler`() {
        // When - Navigate back
        chatViewModel.navigateBack()

        // Then - Navigation handler called
        verify(navigationHandler).navigateUp()
    }

    @Test
    fun `sorted messages are ordered by timestamp`() = runTest {
        // Given - Messages with different timestamps
        val messages = listOf(
            createTestMessage("Third", timestamp = 3000),
            createTestMessage("First", timestamp = 1000),
            createTestMessage("Second", timestamp = 2000),
        )
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(createTestConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(messages))

        val testViewModel = createViewModel()

        // When - Loading messages
        advanceUntilIdle()
        val state = testViewModel.uiState.first()

        // Then - Messages should be sorted by timestamp (oldest first)
        val sortedMessages = state.sortedMessages
        assertEquals("Should have 3 messages", 3, sortedMessages.size)
        assertEquals("First message should be oldest", "First", sortedMessages[0].content)
        assertEquals("Second message", "Second", sortedMessages[1].content)
        assertEquals("Third message should be newest", "Third", sortedMessages[2].content)
    }

    @Test
    fun `other participant name is extracted correctly from direct conversation`() = runTest {
        // Given - Direct conversation with other participant
        val mockConversation = createTestConversation()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(mockConversation))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))

        val testViewModel = createViewModel()

        // When - Loading conversation
        advanceUntilIdle()
        val state = testViewModel.uiState.first()

        // Then - Other participant name extracted
        assertEquals("Should extract other participant name", "Alice Johnson", state.otherParticipant)
    }

    @Test
    fun `whistle conversation exposes the organisation as the header`() = runTest {
        // Given - a whistle row as openWhistle writes it: the organisation's name and logo
        val whistle = createTestConversation().copy(
            name = "Nyx Demo Desk",
            type = ConversationType.WHISTLE,
            avatarUrl = "https://mediator.example/orgs/org_demo/logo.png",
            orgId = "org_demo",
        )
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(whistle))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()

        // When
        advanceUntilIdle()
        val state = testViewModel.uiState.first()

        // Then - the header names the organisation instead of falling back to "Unknown User"
        assertEquals("Nyx Demo Desk", state.headerTitle)
        assertEquals("https://mediator.example/orgs/org_demo/logo.png", state.headerLogoUrl)
    }

    @Test
    fun `error handling works correctly for use case failures`() = runTest {
        // Given - Use case throws exception whose text quotes Room's SQL and an id
        val exception = RuntimeException("no such row: conversations.id = 'conv-secret-1'")
        whenever(getConversationByIdUseCase(conversationId)).thenThrow(exception)

        // The failing use case is hit during initialization
        val testViewModel = createViewModel()

        // When - Loading data fails
        advanceUntilIdle()
        val state = testViewModel.uiState.first()

        // Then - Error state updated
        assertFalse("Should not be loading", state.isLoadingConversation)
        assertNotNull("Should have error message", state.error)
        // A string resource, never the failure's text
        assertEquals(R.string.error_unknown_error, state.error)
        assertFalse("Should not be ready", state.isReady)
    }

    @Test
    fun `retry loading calls use cases again`() = runTest {
        // Given - Failed initial load
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(null))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        advanceUntilIdle()

        // Reset mocks for retry
        val mockConversation = createTestConversation()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(mockConversation))

        // When - Retry loading
        chatViewModel.retryLoading()
        advanceUntilIdle()

        // Then - Use cases called again
        verify(getConversationByIdUseCase, org.mockito.Mockito.atLeast(2)).invoke(conversationId)
        verify(getChatMessagesUseCase, org.mockito.Mockito.atLeast(2)).invoke(eq(conversationId), any())
    }

    @Test
    fun `clear error resets error state`() = runTest {
        // Given - State with error
        val mockConversation = createTestConversation()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(mockConversation))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))

        // Simulate error
        chatViewModel.clearChatError()
        advanceUntilIdle()

        // When - Clear error
        chatViewModel.clearChatError()
        val state = chatViewModel.uiState.first()

        // Then - Error cleared
        assertNull("Should clear error", state.error)
    }

    private fun createTestConversation(): Conversation = Conversation(
        id = conversationId,
        name = null,
        participants = listOf(
            Participant(
                userId = "user_current",
                displayName = "Current User",
                avatarUrl = null,
                role = ParticipantRole.OWNER,
                joinedAt = System.currentTimeMillis() - 86400000,
                isCurrentUser = true,
            ),
            Participant(
                userId = "user_alice",
                displayName = "Alice Johnson",
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = System.currentTimeMillis() - 86400000,
                isCurrentUser = false,
            ),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = System.currentTimeMillis() - 86400000,
        updatedAt = System.currentTimeMillis(),
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun createTestMessages(): List<Message> = listOf(
        createTestMessage("Hello!", timestamp = 1000),
        createTestMessage("How are you?", timestamp = 2000),
    )

    private fun createTestMessage(content: String, timestamp: Long = System.currentTimeMillis()): Message = Message(
        id = "msg_${System.nanoTime()}",
        conversationId = conversationId,
        senderId = "user_alice",
        content = content,
        timestamp = timestamp,
        status = MessageStatus.DELIVERED,
        type = MessageType.TEXT,
    )

    // Drafts

    @Test
    fun `a draft is saved half a second after the last keystroke, with the reply it carries`() = runTest {
        val vm = replyViewModel(searchMessage("theirs", "lunch?", 900))
        vm.startReply("theirs")

        vm.updateMessageInput("sure")
        testScheduler.advanceTimeBy(499)
        testScheduler.runCurrent()
        verify(saveDraftUseCase, never()).invoke(any(), any())

        testScheduler.advanceTimeBy(2)
        testScheduler.runCurrent()
        verify(saveDraftUseCase).invoke(conversationId, ChatDraft("sure", "theirs"))
    }

    @Test
    fun `a message sent before its text was saved leaves no draft`() = runTest {
        advanceUntilIdle()
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage("ok"))

        chatViewModel.updateMessageInput("ok")
        testScheduler.advanceTimeBy(100)
        chatViewModel.sendMessage()
        advanceUntilIdle()

        verify(saveDraftUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `an emptied field or a send clears the stored draft at once`() = runTest {
        advanceUntilIdle()
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage("kept"))

        chatViewModel.updateMessageInput("kept")
        advanceUntilIdle()
        chatViewModel.sendMessage()
        testScheduler.runCurrent()
        chatViewModel.updateMessageInput("again")
        advanceUntilIdle()
        chatViewModel.updateMessageInput("")
        testScheduler.runCurrent()

        verify(saveDraftUseCase, times(2)).invoke(conversationId, ChatDraft(null, null))
    }

    @Test
    fun `a stored draft fills the composer on open with the message it replies to`() = runTest {
        val original = searchMessage("orig", "lunch?", 1000)
        whenever(getConversationByIdUseCase(any())).thenReturn(flowOf(createTestConversation().copy(draftText = "saved", draftReplyToId = "orig")))
        whenever(getChatMessagesUseCase.message("orig")).thenReturn(original)

        val vm = replyViewModel(original)

        assertEquals("saved", vm.uiState.value.messageInput)
        assertEquals("orig", vm.uiState.value.replyingTo?.id)
        verify(saveDraftUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `edit mode stores the draft it interrupted and never the text being edited`() = runTest {
        val vm = replyViewModel(ownMessage("mine", "helo"))
        vm.updateMessageInput("half typed")
        advanceUntilIdle()

        vm.startEdit("mine")
        vm.updateMessageInput("hello")
        advanceUntilIdle()

        verify(saveDraftUseCase).invoke(conversationId, ChatDraft("half typed", null))
        verifyNoMoreInteractions(saveDraftUseCase)
    }

    @Test
    fun `a draft not yet written when the screen goes is flushed, and a new ViewModel opens with it`() = runTest {
        val vm = replyViewModel()
        vm.updateMessageInput("unsent")

        vm.onCleared()

        val draft = argumentCaptor<ChatDraft>()
        verify(saveDraftUseCase).invoke(eq(conversationId), draft.capture())
        assertEquals(ChatDraft("unsent", null), draft.firstValue)
        whenever(getConversationByIdUseCase(any())).thenReturn(flowOf(createTestConversation().copy(draftText = draft.firstValue.text)))
        assertEquals("unsent", replyViewModel().uiState.value.messageInput)
    }

    @Test
    fun `a chat that is not set up on this device keeps the stored draft, and the composer comes back with it`() = runTest {
        chatSetup.value = ChatSetup.BEING_SET_UP
        whenever(getConversationByIdUseCase(any())).thenReturn(flowOf(createTestConversation().copy(draftText = "saved")))

        val vm = replyViewModel()

        assertFalse(vm.uiState.value.showsComposer)
        vm.onCleared()
        advanceUntilIdle()
        verify(saveDraftUseCase, never()).invoke(any(), any())

        chatSetup.value = null
        advanceUntilIdle()

        assertTrue(vm.uiState.value.showsComposer)
        assertEquals("saved", vm.uiState.value.messageInput)
    }

    @Test
    fun `edit mode takes no received image`() = runTest {
        val vm = replyViewModel(ownMessage("mine", "helo"))
        assertEquals(AttachmentSendAvailability.Available, vm.uiState.value.attachAvailability)
        vm.startEdit("mine")

        vm.onImagesReceived { listOf(ReceivedImage(byteArrayOf(1), "image/png")) }
        advanceUntilIdle()

        verify(keepCapturedPhotoUseCase, never()).stage(any(), anyOrNull())
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
    }

    @Test
    fun `a chat that is not set up on this device takes no received image, and says why`() = runTest {
        chatSetup.value = ChatSetup.NOT_SET_UP
        val vm = replyViewModel()
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.transientMessages.collect { told += it } }

        vm.onImagesReceived { listOf(ReceivedImage(byteArrayOf(1), "image/png")) }
        advanceUntilIdle()

        verify(keepCapturedPhotoUseCase, never()).stage(any(), anyOrNull())
        assertEquals(listOf(ChatSetup.NOT_SET_UP.line), told)
        collector.cancel()
    }

    @Test
    fun `a chat that is not set up here is explained as it is first opened, once, and offered once when it can be`() = runTest {
        // what the chat says, whether it can be asked for, whether the word comes up by itself
        for ((setup, offered, shows) in listOf(
            Triple(ChatSetup.NOT_SET_UP, true, true),
            Triple(ChatSetup.NOT_SET_UP, false, true),
            Triple(ChatSetup.BEING_SET_UP, true, true),
            Triple(ChatSetup.BEING_SET_UP, false, false),
            Triple(ChatSetup.WAITING_FOR_MAIN, true, false),
            Triple(null, true, false),
        )) {
            chatSetup.value = setup
            setups.isOffered = offered
            setups.shownWords.clear()

            val first = createViewModel()
            advanceUntilIdle()
            assertEquals("$setup offered=$offered", shows, first.uiState.value.showChatSetup)
            if (!shows) continue
            first.onChatSetupClosed()
            advanceUntilIdle()
            assertFalse(first.uiState.value.showChatSetup)

            val second = createViewModel()
            advanceUntilIdle()
            assertFalse("$setup offered=$offered, opened again", second.uiState.value.showChatSetup)
            if (offered) continue

            // The offer comes up at the first opening it can be made at, and once
            setups.isOffered = true
            val third = createViewModel()
            advanceUntilIdle()
            assertTrue("$setup, offered later", third.uiState.value.showChatSetup)
            third.onChatSetupClosed()
            advanceUntilIdle()
            val fourth = createViewModel()
            advanceUntilIdle()
            assertFalse("$setup, opened after the offer", fourth.uiState.value.showChatSetup)
        }
    }

    @Test
    fun `the menu opens the word every time where the chat can be asked for, and not while an ask is on its way`() = runTest {
        setups.isOffered = true
        setups.shownWords += conversationId to true
        chatSetup.value = ChatSetup.NOT_SET_UP
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onMoreOptions()

        vm.onChatSetupRequested()

        assertTrue(vm.uiState.value.showChatSetup)
        assertFalse(vm.uiState.value.showChatMenu)

        chatSetup.value = ChatSetup.SETTING_UP
        advanceUntilIdle()
        assertFalse(vm.uiState.value.canAskForChat)
        assertFalse(vm.uiState.value.showChatSetup)
    }

    @Test
    fun `yes asks for the chat, and an ask that cannot be made says so`() = runTest {
        setups.isOffered = true
        setups.answer = kotlinx.coroutines.CompletableDeferred()
        chatSetup.value = ChatSetup.NOT_SET_UP
        val vm = createViewModel()
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.transientMessages.collect { told += it } }
        advanceUntilIdle()

        vm.onChatSetupAccepted()
        advanceUntilIdle()
        setups.answer.complete(false)
        advanceUntilIdle()

        assertEquals(listOf(conversationId), setups.asked)
        assertFalse(vm.uiState.value.showChatSetup)
        assertEquals(listOf(R.string.error_needs_connection), told)
        collector.cancel()
    }

    // Replies

    private suspend fun TestScope.replyViewModel(vararg messages: Message): ChatViewModel {
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(messages.toList()))
        val vm = createViewModel()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `startReply quotes the message's id, sender, kind and text`() = runTest {
        val original = searchMessage("orig", "lunch?", 1000)
        val vm = replyViewModel(original)

        vm.startReply("orig")

        assertEquals(ReplyTo(id = "orig", senderId = "user_alice", kind = ReplyKind.TEXT, text = "lunch?"), vm.uiState.value.replyingTo)
    }

    @Test
    fun `startReply names the original by the wire id its sender gave it, not by the local id`() = runTest {
        val original = searchMessage("local-orig", "lunch?", 1000).copy(wireId = "wire-orig")
        val vm = replyViewModel(original)

        vm.startReply("local-orig")

        assertEquals(ReplyTo(id = "wire-orig", senderId = "user_alice", kind = ReplyKind.TEXT, text = "lunch?"), vm.uiState.value.replyingTo)
    }

    @Test
    fun `startReply names our own message from before a rejoin by the DID it travelled under`() = runTest {
        // Our message was refiled under the new group DID; Alice and the rest still hold it under the old one
        val original = searchMessage("orig", "lunch?", 1000).copy(senderId = "did:new", wireSenderId = "did:old")
        val vm = replyViewModel(original)

        vm.startReply("orig")

        assertEquals(ReplyTo(id = "orig", senderId = "did:old", kind = ReplyKind.TEXT, text = "lunch?"), vm.uiState.value.replyingTo)
    }

    @Test
    fun `startReply cuts a long original to the snippet length`() = runTest {
        val vm = replyViewModel(searchMessage("orig", "x".repeat(500), 1000))

        vm.startReply("orig")

        assertEquals(ReplyToCodec.MAX_SNIPPET_CODE_POINTS, vm.uiState.value.replyingTo?.text?.length)
    }

    @Test
    fun `startReply ignores a message that is not here and cancelReply drops the reply`() = runTest {
        val vm = replyViewModel(searchMessage("orig", "lunch?", 1000))

        vm.startReply("nope")
        assertNull(vm.uiState.value.replyingTo)

        vm.startReply("orig")
        vm.cancelReply()
        assertNull(vm.uiState.value.replyingTo)
    }

    @Test
    fun `startReply is ignored while searching`() = runTest {
        val vm = replyViewModel(searchMessage("orig", "lunch?", 1000))
        vm.onSearchStarted()

        vm.startReply("orig")

        assertNull(vm.uiState.value.replyingTo)
    }

    @Test
    fun `a text send carries the reply and clears it`() = runTest {
        val vm = replyViewModel(searchMessage("orig", "lunch?", 1000))
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage("yes"))
        vm.startReply("orig")
        vm.updateMessageInput("yes")

        vm.sendMessage()
        advanceUntilIdle()

        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertEquals("orig", params.firstValue.replyTo?.id)
        assertNull(vm.uiState.value.replyingTo)
    }

    @Test
    fun `a send with no reply picked carries none`() = runTest {
        val vm = replyViewModel(searchMessage("orig", "lunch?", 1000))
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage("hi"))
        vm.updateMessageInput("hi")

        vm.sendMessage()
        advanceUntilIdle()

        val params = argumentCaptor<SendMessageParams>()
        verify(sendMessageUseCase).invoke(params.capture())
        assertNull(params.firstValue.replyTo)
    }

    @Test
    fun `a text that could not be stored comes back to the composer with its reply, and is told`() = runTest {
        // Given a reply and a draft, and a use case that throws before anything is stored
        val vm = replyViewModel(searchMessage("orig", "lunch?", 1000))
        whenever(sendMessageUseCase(any())).thenThrow(IllegalStateException("disk full"))
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.transientMessages.collect { told += it } }
        vm.startReply("orig")
        vm.updateMessageInput("yes, noon")

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then the text and the reply are where the person left them, and the failure is said
        assertEquals("yes, noon", vm.uiState.value.messageInput)
        assertEquals("orig", vm.uiState.value.replyingTo?.id)
        assertEquals(listOf(R.string.chat_send_failed_draft_restored), told)
        collector.cancel()
    }

    @Test
    fun `a text that fails is put in front of what was typed meanwhile`() = runTest {
        val vm = replyViewModel(searchMessage("orig", "lunch?", 1000))
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        whenever(sendMessageUseCase(any())).doSuspendableAnswer {
            release.await()
            throw IllegalStateException("disk full")
        }
        vm.updateMessageInput("first")
        vm.sendMessage()
        runCurrent()
        vm.updateMessageInput("second")

        release.complete(Unit)
        advanceUntilIdle()

        assertEquals("first\nsecond", vm.uiState.value.messageInput)
    }

    @Test
    fun `a text that is stored leaves the composer empty and says nothing`() = runTest {
        val vm = replyViewModel(searchMessage("orig", "lunch?", 1000))
        whenever(sendMessageUseCase(any())).thenReturn(createTestMessage("ok"))
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.transientMessages.collect { told += it } }
        vm.updateMessageInput("ok")

        vm.sendMessage()
        advanceUntilIdle()

        assertEquals("", vm.uiState.value.messageInput)
        assertEquals(emptyList<Int>(), told)
        collector.cancel()
    }

    // Edit mode

    private fun ownMessage(id: String, content: String) = searchMessage(id, content, 1000).copy(senderId = "user_current")

    @Test
    fun `startEdit puts our text in the field, remembers the draft and the reply, and drops the reply`() = runTest {
        val vm = replyViewModel(searchMessage("theirs", "lunch?", 900), ownMessage("mine", "helo"))
        vm.updateMessageInput("half typed")
        vm.startReply("theirs")

        vm.startEdit("mine")

        val state = vm.uiState.value
        assertEquals(EditingMessage("mine", "helo"), state.editing)
        assertEquals("helo", state.messageInput)
        assertNull(state.replyingTo)
        assertTrue(state.isEditing)
        assertFalse("nothing changed yet", state.canSendDraft)

        vm.cancelEdit()

        val after = vm.uiState.value
        assertNull(after.editing)
        assertEquals("half typed", after.messageInput)
        assertEquals("theirs", after.replyingTo?.id)
    }

    @Test
    fun `startEdit is ignored for someone else's message, an attachment or a message that is not here`() = runTest {
        val vm = replyViewModel(
            searchMessage("theirs", "lunch?", 900),
            ownMessage("pic", "caption").copy(type = MessageType.IMAGE),
        )

        for (id in listOf("theirs", "pic", "gone", "nope")) {
            vm.startEdit(id)
            assertNull(id, vm.uiState.value.editing)
        }
    }

    @Test
    fun `an edit leaves the composer without the attach control or the mic and takes no reply`() = runTest {
        val vm = replyViewModel(ownMessage("mine", "helo"))
        vm.startEdit("mine")

        val state = vm.uiState.value

        assertEquals(AttachmentSendAvailability.Hidden, state.attachAvailability)
        assertFalse(state.showsVoiceRecorder)
        assertFalse(state.canReply)
    }

    @Test
    fun `an edit can be sent only when the text changed and has something in it`() = runTest {
        val vm = replyViewModel(ownMessage("mine", "helo"))
        vm.startEdit("mine")

        vm.updateMessageInput("helo ")
        assertFalse("only whitespace differs", vm.uiState.value.canSendDraft)
        vm.updateMessageInput("   ")
        assertFalse(vm.uiState.value.canSendDraft)
        vm.updateMessageInput("hello")
        assertTrue(vm.uiState.value.canSendDraft)
    }

    @Test
    fun `sending an edit hands the trimmed text to the edit and ends the mode, sending no new message`() = runTest {
        val vm = replyViewModel(ownMessage("mine", "helo"))
        whenever(editMessageUseCase("mine", "hello", null)).thenReturn(EditOutcome.EDITED)
        vm.updateMessageInput("draft")
        vm.startEdit("mine")
        vm.updateMessageInput("  hello  ")

        vm.sendMessage()
        advanceUntilIdle()

        verify(editMessageUseCase).invoke("mine", "hello", null)
        verify(sendMessageUseCase, never()).invoke(any())
        assertNull(vm.uiState.value.editing)
        assertEquals("the draft from before the edit is back", "draft", vm.uiState.value.messageInput)
    }

    @Test
    fun `an unchanged text ends the mode without an edit`() = runTest {
        val vm = replyViewModel(ownMessage("mine", "helo"))
        vm.startEdit("mine")

        vm.sendMessage()
        advanceUntilIdle()

        verify(editMessageUseCase, never()).invoke(any(), any(), any(), any())
        assertNull(vm.uiState.value.editing)
    }

    @Test
    fun `a refused edit is told and ends the mode`() = runTest {
        val vm = replyViewModel(ownMessage("mine", "helo"))
        whenever(editMessageUseCase("mine", "hello", null)).thenReturn(EditOutcome.REFUSED)
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.transientMessages.collect { told += it } }
        vm.startEdit("mine")
        vm.updateMessageInput("hello")

        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(listOf(R.string.message_edit_refused), told)
        assertNull(vm.uiState.value.editing)
        collector.cancel()
    }

    @Test
    fun `the mode ends when the message being edited is deleted meanwhile`() = runTest {
        val flow = kotlinx.coroutines.flow.MutableStateFlow(listOf(ownMessage("mine", "helo")))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            flow.map { messages -> MessageWindow(messages, hasOlder = false) },
        )
        val vm = createViewModel()
        advanceUntilIdle()
        vm.updateMessageInput("draft")
        vm.startEdit("mine")
        assertNotNull(vm.uiState.value.editing)

        flow.value = emptyList()
        advanceUntilIdle()

        assertNull(vm.uiState.value.editing)
        assertEquals("draft", vm.uiState.value.messageInput)
    }

    @Test
    fun `the mode stays when the message being edited scrolls out of the window but is still stored`() = runTest {
        val mine = ownMessage("mine", "helo")
        val flow = kotlinx.coroutines.flow.MutableStateFlow(listOf(mine))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            flow.map { messages -> MessageWindow(messages, hasOlder = true) },
        )
        whenever(getChatMessagesUseCase.message("mine")).thenReturn(mine)
        val vm = createViewModel()
        advanceUntilIdle()
        vm.updateMessageInput("draft")
        vm.startEdit("mine")
        vm.updateMessageInput("hello")

        flow.value = listOf(searchMessage("newer", "x", 2000))
        advanceUntilIdle()

        assertEquals(EditingMessage("mine", "helo"), vm.uiState.value.editing)
        assertEquals("what was typed is kept", "hello", vm.uiState.value.messageInput)
    }

    @Test
    fun `the mode ends when the message being edited is no longer stored`() = runTest {
        val flow = kotlinx.coroutines.flow.MutableStateFlow(listOf(ownMessage("mine", "helo")))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            flow.map { messages -> MessageWindow(messages, hasOlder = false) },
        )
        whenever(getChatMessagesUseCase.message("mine")).thenReturn(null)
        val vm = createViewModel()
        advanceUntilIdle()
        vm.updateMessageInput("draft")
        vm.startEdit("mine")

        flow.value = emptyList()
        advanceUntilIdle()

        assertNull(vm.uiState.value.editing)
        assertEquals("draft", vm.uiState.value.messageInput)
    }

    @Test
    fun `the window does not shrink while a message is being edited`() = runTest {
        val limits = mutableListOf<Int>()
        val stored = history(2 * ChatWindow.WINDOW_PAGE - 1).map { it.copy(id = "h${it.id}") } + ownMessage("mine", "helo")
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenAnswer { call ->
            call.getArgument<kotlinx.coroutines.flow.Flow<Int>>(1).map { limit ->
                limits += limit
                MessageWindow(stored.takeLast(limit), hasOlder = limit < stored.size)
            }
        }
        val vm = createViewModel()
        advanceUntilIdle()
        vm.loadOlder()
        advanceUntilIdle()
        val grown = limits.last()
        assertTrue(grown > ChatWindow.WINDOW_PAGE)
        vm.startEdit("mine")

        vm.onAtLatest()
        advanceUntilIdle()

        assertEquals("no new window was asked for", grown, limits.last())
        vm.cancelEdit()
        vm.onAtLatest()
        advanceUntilIdle()
        assertEquals(ChatWindow.WINDOW_PAGE, limits.last())
    }

    // Scroll target (arriving from message search)

    @Test
    fun `setScrollToMessage stores the target the screen should scroll to`() = runTest {
        // Given
        advanceUntilIdle()

        // When - navigation arrived from a message search result
        chatViewModel.setScrollToMessage("message_42")
        advanceUntilIdle()

        // Then
        assertEquals("message_42", chatViewModel.uiState.first().scrollToMessageId)
    }

    @Test
    fun `clearScrollToMessage drops the target once the screen has scrolled`() = runTest {
        // Given
        advanceUntilIdle()
        chatViewModel.setScrollToMessage("message_42")
        advanceUntilIdle()

        // When
        chatViewModel.clearScrollToMessage()
        advanceUntilIdle()

        // Then - the highlight is a one-shot, so re-entering the chat must not re-trigger it
        assertNull(chatViewModel.uiState.first().scrollToMessageId)
    }

    @Test
    fun `setScrollToMessage replaces an earlier target`() = runTest {
        // Given
        advanceUntilIdle()
        chatViewModel.setScrollToMessage("message_1")
        advanceUntilIdle()

        // When - a second search result lands before the first was consumed
        chatViewModel.setScrollToMessage("message_2")
        advanceUntilIdle()

        // Then
        assertEquals("message_2", chatViewModel.uiState.first().scrollToMessageId)
    }

    @Test
    fun `scroll target starts unset`() = runTest {
        // Given - a chat opened without a search result behind it
        advanceUntilIdle()

        // Then
        assertNull(chatViewModel.uiState.first().scrollToMessageId)
    }

    // Composer visibility
    //
    // The chat data observation's stateIn initial value clears both loading flags before any row
    // arrives, so the composer keys off the conversation row itself.

    @Test
    fun `the composer is off until the conversation has loaded`() = runTest {
        // Given - the default DIRECT ACTIVE conversation
        val testViewModel = createViewModel()

        // Then - nothing has loaded yet
        assertFalse(testViewModel.uiState.value.showsComposer)

        // When
        advanceUntilIdle()

        // Then
        assertTrue(testViewModel.uiState.value.showsComposer)
    }

    @Test
    fun `the composer waits for a conversation row that has not arrived`() = runTest {
        // Given - a conversation flow that has not emitted yet
        val conversationFlow = MutableSharedFlow<Conversation?>(replay = 1)
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(conversationFlow)
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()

        // When
        advanceUntilIdle()

        // Then - the loading flags are already clear, and still there is no composer
        val waiting = testViewModel.uiState.value
        assertNull(waiting.conversation)
        assertFalse(waiting.isLoadingConversation)
        assertFalse(waiting.showsComposer)

        // When the row arrives
        conversationFlow.emit(createTestConversation())
        advanceUntilIdle()

        // Then
        assertTrue(testViewModel.uiState.value.showsComposer)
    }

    @Test
    fun `a conversation that is not found has no composer`() = runTest {
        // Given - a conversation deleted while the chat was being opened
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(null))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()

        // When
        advanceUntilIdle()

        // Then
        val state = testViewModel.uiState.value
        assertNull(state.conversation)
        assertFalse(state.showsComposer)
    }

    @Test
    fun `a closed whistle never shows its composer on the way in`() = runTest {
        // Given - every state the screen would render, from construction on
        val testViewModel = whistleViewModel(status = ConversationStatus.CLOSED)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            testViewModel.uiState.map { it.showsComposer }.toList(seen)
        }

        // When
        advanceUntilIdle()

        // Then - not even for the frames before the row arrives
        assertTrue(testViewModel.uiState.value.isWhistleClosed)
        assertEquals(listOf(false), seen.distinct())
    }

    @Test
    fun `a loaded one-to-one conversation shows its composer`() = runTest {
        // Given - the default DIRECT ACTIVE conversation
        val testViewModel = createViewModel()

        // When
        advanceUntilIdle()

        // Then
        val state = testViewModel.uiState.value
        assertTrue(state.showsComposer)
        assertTrue(state.canSendMessage)
    }

    @Test
    fun `a loaded group shows its composer`() = runTest {
        // Given
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(groupConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()

        // When
        advanceUntilIdle()

        // Then
        val state = testViewModel.uiState.value
        assertTrue(state.isGroup)
        assertTrue(state.showsComposer)
        assertTrue(state.canSendMessage)
    }

    // Leaving a group

    @Test
    fun `Leave group from the menu swaps the menu for the confirmation`() = runTest {
        // Given an active group with its menu up
        val testViewModel = groupViewModel()
        testViewModel.onMoreOptions()

        // When
        testViewModel.onLeaveGroupClicked()

        // Then
        val state = testViewModel.uiState.first()
        assertFalse(state.showChatMenu)
        assertTrue(state.showLeaveGroupConfirmation)
        verify(leaveGroupUseCase, never()).invoke(any(), anyOrNull())
    }

    @Test
    fun `cancelling the confirmation leaves the group as it was`() = runTest {
        // Given
        val testViewModel = groupViewModel()
        testViewModel.onLeaveGroupClicked()

        // When
        testViewModel.onLeaveGroupDismissed()
        advanceUntilIdle()

        // Then
        assertFalse(testViewModel.uiState.first().showLeaveGroupConfirmation)
        verify(leaveGroupUseCase, never()).invoke(any(), anyOrNull())
    }

    @Test
    fun `confirming leaves the group and says so`() = runTest {
        // Given
        whenever(leaveGroupUseCase(conversationId)).thenReturn(Result.success(Unit))
        val testViewModel = groupViewModel()
        val toasts = toastsOf(testViewModel)
        testViewModel.onLeaveGroupClicked()

        // When
        testViewModel.onLeaveGroupConfirmed()
        advanceUntilIdle()

        // Then
        verify(leaveGroupUseCase).invoke(conversationId)
        val state = testViewModel.uiState.first()
        assertFalse(state.showLeaveGroupConfirmation)
        assertFalse(state.isLeavingGroup)
        assertEquals(listOf(R.string.group_left_toast), toasts)
    }

    @Test
    fun `a leave that fails says so`() = runTest {
        // Given
        whenever(leaveGroupUseCase(conversationId)).thenReturn(Result.failure(IllegalStateException("database locked")))
        val testViewModel = groupViewModel()
        val toasts = toastsOf(testViewModel)
        testViewModel.onLeaveGroupClicked()

        // When
        testViewModel.onLeaveGroupConfirmed()
        advanceUntilIdle()

        // Then
        assertFalse(testViewModel.uiState.first().isLeavingGroup)
        assertEquals(listOf(R.string.group_leave_failed), toasts)
    }

    @Test
    fun `leaving is not offered outside an active group`() = runTest {
        // Given a one-to-one chat, and a group we already left
        val direct = createViewModel()
        val leftGroup = groupConversation().copy(id = "group-left", status = ConversationStatus.CLOSED)
        whenever(getConversationByIdUseCase("group-left")).thenReturn(flowOf(leftGroup))
        whenever(getChatMessagesUseCase(eq("group-left"), any())).thenReturn(windowFlowOf(emptyList()))
        val left = createViewModel(id = "group-left")
        advanceUntilIdle()

        // When
        direct.onLeaveGroupClicked()
        direct.onLeaveGroupConfirmed()
        left.onLeaveGroupClicked()
        left.onLeaveGroupConfirmed()
        advanceUntilIdle()

        // Then neither asks, and nothing is left
        assertFalse(direct.uiState.first().showLeaveGroupConfirmation)
        assertFalse(left.uiState.first().showLeaveGroupConfirmation)
        verify(leaveGroupUseCase, never()).invoke(any(), anyOrNull())
    }

    @Test
    fun `a group we left keeps no composer and offers no invite`() = runTest {
        // Given
        val leftGroup = groupConversation().copy(status = ConversationStatus.CLOSED)
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(leftGroup))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()
        advanceUntilIdle()

        // When
        testViewModel.onAddMembersClicked()
        advanceUntilIdle()

        // Then
        val state = testViewModel.uiState.first()
        assertTrue(state.isGroupLeft)
        assertFalse(state.showsComposer)
        assertFalse(state.canSendMessage)
        assertFalse(state.canRetrySend)
        verify(navigationHandler, never()).navigate(any<String>(), any())
    }

    @Test
    fun `a group we left retries no failed message, from the bubble or from a tile`() = runTest {
        // Given
        val leftGroup = groupConversation().copy(status = ConversationStatus.CLOSED)
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(leftGroup))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()
        advanceUntilIdle()

        // When the user taps retry on a failed text and on a failed attachment's tile
        testViewModel.onRetryMessage("failed_message_1")
        testViewModel.onAttachmentAction(attachmentUi(TransferState.FAILED, isOwn = true), AttachmentAction.RETRY)
        advanceUntilIdle()

        // Then nothing is re-sent
        verifyNoInteractions(resendMessageUseCase)
    }

    /** A view model over an ACTIVE group, loaded. */
    // Removing a member (docs/protocols/groups.md, "Leaving and removal")

    @Test
    fun `the creator is offered the removal of every other member, and never of themselves`() = runTest {
        // Given we created the group
        groupAdmin.value = GroupAdmin(isUs = true)

        // When
        val testViewModel = groupViewModelWithMembers()

        // Then
        val state = testViewModel.uiState.first()
        assertTrue(state.canRemoveMembers)
        assertEquals(listOf(false, true), state.members.map { it.canRemove })
    }

    @Test
    fun `a member who did not create the group is offered no removal, and the action does nothing`() = runTest {
        // Given we joined somebody else's group
        groupAdmin.value = GroupAdmin()
        val testViewModel = groupViewModelWithMembers()

        // When the action is asked for anyway
        testViewModel.onRemoveMemberClicked(PEER_GROUP_DID)
        testViewModel.onRemoveMemberConfirmed()
        advanceUntilIdle()

        // Then
        val state = testViewModel.uiState.first()
        assertFalse(state.canRemoveMembers)
        assertTrue(state.members.none { it.canRemove })
        assertNull(state.memberPendingRemoval)
        verify(removeGroupMemberUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `the remove action closes the member sheet and asks first, naming the member`() = runTest {
        // Given the creator has the member sheet open
        groupAdmin.value = GroupAdmin(isUs = true)
        val testViewModel = groupViewModelWithMembers()
        testViewModel.onHeaderClicked()

        // When
        testViewModel.onRemoveMemberClicked(PEER_GROUP_DID)

        // Then
        val state = testViewModel.uiState.first()
        assertFalse(state.showMembersSheet)
        assertEquals(PEER_GROUP_DID, state.memberPendingRemoval?.groupDid)
        assertEquals("Mark Anderson", state.memberPendingRemoval?.name)
        verify(removeGroupMemberUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `the remove action is not offered on our own row`() = runTest {
        // Given
        groupAdmin.value = GroupAdmin(isUs = true)
        val testViewModel = groupViewModelWithMembers()

        // When
        testViewModel.onRemoveMemberClicked(OWN_GROUP_DID)

        // Then
        assertNull(testViewModel.uiState.first().memberPendingRemoval)
    }

    @Test
    fun `cancelling the removal keeps the member`() = runTest {
        // Given
        groupAdmin.value = GroupAdmin(isUs = true)
        val testViewModel = groupViewModelWithMembers()
        testViewModel.onRemoveMemberClicked(PEER_GROUP_DID)

        // When
        testViewModel.onRemoveMemberDismissed()
        advanceUntilIdle()

        // Then
        assertNull(testViewModel.uiState.first().memberPendingRemoval)
        verify(removeGroupMemberUseCase, never()).invoke(any(), any())
    }

    @Test
    fun `confirming removes the member and says so`() = runTest {
        // Given
        groupAdmin.value = GroupAdmin(isUs = true)
        whenever(removeGroupMemberUseCase(conversationId, PEER_GROUP_DID)).thenReturn(Result.success(Unit))
        val testViewModel = groupViewModelWithMembers()
        val toasts = toastsOf(testViewModel)
        testViewModel.onRemoveMemberClicked(PEER_GROUP_DID)

        // When
        testViewModel.onRemoveMemberConfirmed()
        advanceUntilIdle()

        // Then
        verify(removeGroupMemberUseCase).invoke(conversationId, PEER_GROUP_DID)
        val state = testViewModel.uiState.first()
        assertNull(state.memberPendingRemoval)
        assertFalse(state.isRemovingMember)
        assertEquals(listOf(R.string.group_removed_toast), toasts)
    }

    @Test
    fun `a removal that fails says so`() = runTest {
        // Given
        groupAdmin.value = GroupAdmin(isUs = true)
        whenever(removeGroupMemberUseCase(conversationId, PEER_GROUP_DID)).thenReturn(Result.failure(IllegalStateException("database locked")))
        val testViewModel = groupViewModelWithMembers()
        val toasts = toastsOf(testViewModel)
        testViewModel.onRemoveMemberClicked(PEER_GROUP_DID)

        // When
        testViewModel.onRemoveMemberConfirmed()
        advanceUntilIdle()

        // Then
        assertEquals(listOf(R.string.group_remove_failed), toasts)
        assertFalse(testViewModel.uiState.first().isRemovingMember)
    }

    @Test
    fun `the admin's leave hands the group to the member picked, the longest standing one until then`() = runTest {
        // Given we are the admin and the other member can take over
        groupAdmin.value = GroupAdmin(isUs = true, successors = listOf(PEER_GROUP_DID))
        whenever(leaveGroupUseCase(any(), anyOrNull())).thenReturn(Result.success(Unit))
        val testViewModel = groupViewModelWithMembers()
        testViewModel.onLeaveGroupClicked()
        val sheet = testViewModel.uiState.first().leaveAsAdmin as LeaveAsAdmin.Choose
        assertEquals(PEER_GROUP_DID, sheet.chosen)

        // When
        testViewModel.onLeaveGroupConfirmed()
        advanceUntilIdle()

        // Then
        verify(leaveGroupUseCase).invoke(conversationId, PEER_GROUP_DID)
    }

    @Test
    fun `the admin's delete of the group's chat hands the group to the member the dialog showed`() = runTest {
        groupAdmin.value = GroupAdmin(isUs = true, successors = listOf(PEER_GROUP_DID))
        whenever(deleteConversationUseCase(conversationId, successor = PEER_GROUP_DID)).thenReturn(DeleteConversationUseCase.Result.Success)
        val testViewModel = groupViewModelWithMembers()

        testViewModel.onDeleteConfirmed(false)
        advanceUntilIdle()

        verify(deleteConversationUseCase).invoke(conversationId, successor = PEER_GROUP_DID)
    }

    @Test
    fun `a linked device's leave of a group it administers sends nothing`() = runTest {
        // Given
        groupAdmin.value = GroupAdmin(isUs = true, successors = listOf(PEER_GROUP_DID), onMainDevice = false)
        val testViewModel = groupViewModelWithMembers()
        testViewModel.onLeaveGroupClicked()

        // When
        testViewModel.onLeaveGroupConfirmed()
        advanceUntilIdle()

        // Then
        assertEquals(LeaveAsAdmin.OnMainDevice, testViewModel.uiState.first().leaveAsAdmin)
        verify(leaveGroupUseCase, never()).invoke(any(), anyOrNull())
    }

    @Test
    fun `a group without an admin offers a new one with the same members`() = runTest {
        // Given
        groupAdmin.value = GroupAdmin(isGone = true)
        val testViewModel = groupViewModelWithMembers()

        // When
        testViewModel.onNewGroupWithSameMembers()
        advanceUntilIdle()

        // Then
        verify(newConversationRoutes).newGroup(groupConversation().name.orEmpty(), conversationId)
    }

    @Test
    fun `a group its creator closed by removing us reads as removed, one we left as left`() = runTest {
        // Given a CLOSED group
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(groupConversation().copy(status = ConversationStatus.CLOSED)))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()
        advanceUntilIdle()

        // Then while nothing says we were removed, it reads as left
        assertTrue(testViewModel.uiState.first().isGroupLeft)
        assertFalse(testViewModel.uiState.first().isGroupRemoved)

        // And once the repository says its creator removed us, it reads as removed
        groupsWeWereRemovedFrom.value = setOf(conversationId)
        advanceUntilIdle()
        val state = testViewModel.uiState.first()
        assertTrue(state.isGroupLeft)
        assertTrue(state.isGroupRemoved)
        assertFalse(state.canRemoveMembers)
    }

    /** An ACTIVE group whose member table lists us and Mark Anderson. */
    private suspend fun TestScope.groupViewModelWithMembers(): ChatViewModel {
        whenever(getGroupMembersUseCase(conversationId)).thenReturn(
            flowOf(listOf(GroupMember("Current User", OWN_GROUP_DID), GroupMember("Mark Anderson", PEER_GROUP_DID))),
        )
        return groupViewModel()
    }

    private suspend fun TestScope.groupViewModel(): ChatViewModel {
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(groupConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        return createViewModel().also { advanceUntilIdle() }
    }

    @Test
    fun `a loaded open whistle shows its composer`() = runTest {
        // Given
        val testViewModel = whistleViewModel()

        // When
        advanceUntilIdle()

        // Then
        val state = testViewModel.uiState.value
        assertTrue(state.isWhistle)
        assertTrue(state.showsComposer)
        assertTrue(state.canSendMessage)
    }

    @Test
    fun `a loaded pending whistle shows its composer but it takes no input`() = runTest {
        // Given - acceptance opens it, so it stays in place, disabled
        val testViewModel = whistleViewModel(status = ConversationStatus.PENDING)

        // When
        advanceUntilIdle()

        // Then
        val state = testViewModel.uiState.value
        assertTrue(state.isWhistlePending)
        assertTrue(state.showsComposer)
        assertFalse(state.canSendMessage)
    }

    // Header overflow menu

    @Test
    fun `onMoreOptions opens the chat menu once the conversation has loaded`() = runTest {
        // Given
        advanceUntilIdle()

        // When
        chatViewModel.onMoreOptions()
        advanceUntilIdle()

        // Then
        assertTrue(chatViewModel.uiState.first().showChatMenu)
    }

    @Test
    fun `Media, links and files closes the menu and opens the media screen of this conversation`() = runTest {
        // Given
        advanceUntilIdle()
        chatViewModel.onMoreOptions()
        advanceUntilIdle()
        assertTrue(chatViewModel.uiState.first().showChatMenu)

        // When
        chatViewModel.onMediaClicked()

        // Then
        assertFalse(chatViewModel.uiState.first().showChatMenu)
        verify(navigationHandler).navigate(eq(Destinations.conversationMediaRoute(conversationId)), any())
    }

    @Test
    fun `a whistle thread opens the media screen from its menu too`() = runTest {
        // Given
        val whistle = createTestConversation().copy(name = "Nyx Demo Desk", type = ConversationType.WHISTLE, orgId = "org_demo")
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(whistle))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()
        advanceUntilIdle()

        // When
        testViewModel.onMoreOptions()
        testViewModel.onMediaClicked()

        // Then
        verify(navigationHandler).navigate(eq(Destinations.conversationMediaRoute(conversationId)), any())
    }

    @Test
    fun `the timer sheet replaces the menu and a choice goes to the use case and closes it`() = runTest {
        advanceUntilIdle()
        chatViewModel.onMoreOptions()
        advanceUntilIdle()
        assertTrue(chatViewModel.uiState.first().canSetTimer)

        chatViewModel.onTimerSheetRequested()
        val sheet = chatViewModel.uiState.first()
        assertTrue(sheet.showTimerSheet)
        assertFalse(sheet.showChatMenu)

        chatViewModel.onTimerOptionChosen(3_600)
        advanceUntilIdle()

        assertFalse(chatViewModel.uiState.first().showTimerSheet)
        verify(setChatTimerUseCase).invoke(any(), eq(3_600), eq(true))
    }

    @Test
    fun `onMoreOptions stays closed while the conversation is still null`() = runTest {
        // Given - a chat whose conversation never resolves
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(null))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val testViewModel = createViewModel()
        advanceUntilIdle()

        // When - the sheet would have nothing to render
        testViewModel.onMoreOptions()
        advanceUntilIdle()

        // Then
        assertFalse(testViewModel.uiState.first().showChatMenu)
    }

    @Test
    fun `MUTE from the header menu asks how long, and the choice mutes this conversation until then`() = runTest {
        // Given
        whenever(setConversationMutedUseCase.invoke(eq(conversationId), anyOrNull()))
            .thenReturn(SetConversationMutedUseCase.Result.Success(null))
        advanceUntilIdle()
        chatViewModel.onMoreOptions()

        // When
        chatViewModel.onChatMenuActionClicked(ChatMenuAction.MUTE)
        advanceUntilIdle()

        // Then - nothing is muted yet
        assertFalse("Menu should close after the action", chatViewModel.uiState.first().showChatMenu)
        assertTrue(chatViewModel.uiState.first().showMuteSheet)
        verifyNoInteractions(setConversationMutedUseCase)

        // When
        chatViewModel.onMuteChosen(MuteDuration.ALWAYS)
        advanceUntilIdle()

        // Then
        verify(setConversationMutedUseCase).invoke(conversationId, Conversation.MUTED_ALWAYS)
        assertFalse(chatViewModel.uiState.first().showMuteSheet)
    }

    @Test
    fun `UNMUTE from the header menu clears the mute`() = runTest {
        whenever(setConversationMutedUseCase.invoke(eq(conversationId), anyOrNull()))
            .thenReturn(SetConversationMutedUseCase.Result.Success(null))
        advanceUntilIdle()
        chatViewModel.onMoreOptions()

        chatViewModel.onChatMenuActionClicked(ChatMenuAction.UNMUTE)
        advanceUntilIdle()

        verify(setConversationMutedUseCase).invoke(conversationId, null)
    }

    @Test
    fun `a mute that could not be saved is told`() = runTest {
        // Given
        whenever(setConversationMutedUseCase.invoke(eq(conversationId), anyOrNull()))
            .thenReturn(SetConversationMutedUseCase.Result.Error(errorType = "SQLiteException"))
        advanceUntilIdle()
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { chatViewModel.transientMessages.collect { told += it } }
        chatViewModel.onMoreOptions()

        // When
        chatViewModel.onChatMenuActionClicked(ChatMenuAction.MUTE)
        chatViewModel.onMuteChosen(MuteDuration.HOUR)
        advanceUntilIdle()

        // Then
        assertEquals(listOf(R.string.error_conversation_update_failed), told)
        collector.cancel()
    }

    @Test
    fun `DELETE from the header menu asks for confirmation first`() = runTest {
        // Given
        advanceUntilIdle()
        chatViewModel.onMoreOptions()

        // When
        chatViewModel.onChatMenuActionClicked(ChatMenuAction.DELETE)
        advanceUntilIdle()

        // Then
        verifyNoInteractions(deleteConversationUseCase)
        val state = chatViewModel.uiState.first()
        assertFalse("Menu gives way to the confirmation", state.showChatMenu)
        assertTrue("Confirmation should be showing", state.showDeleteConfirmation)
    }

    @Test
    fun `confirmed delete removes the conversation and leaves the screen`() = runTest {
        // Given
        whenever(deleteConversationUseCase(conversationId))
            .thenReturn(DeleteConversationUseCase.Result.Success)
        advanceUntilIdle()

        // When
        chatViewModel.onDeleteConfirmed(false)
        advanceUntilIdle()

        // Then - nothing left to show here
        verify(deleteConversationUseCase).invoke(conversationId)
        verify(navigationHandler).navigateUp()
        assertFalse(chatViewModel.uiState.first().showDeleteConfirmation)
    }

    @Test
    fun `a delete that asked the other side tells whom and leaves the screen`() = runTest {
        // Given
        whenever(deleteConversationUseCase(conversationId, forEveryone = true))
            .thenReturn(DeleteConversationUseCase.Result.Asked("Alice Johnson"))
        advanceUntilIdle()

        // When
        chatViewModel.onDeleteConfirmed(true)
        advanceUntilIdle()

        // Then
        verify(globalModalManager).showDeleteAsked("Alice Johnson")
        verify(navigationHandler).navigateUp()
    }

    @Test
    fun `failed delete keeps the user in the chat`() = runTest {
        // Given
        whenever(deleteConversationUseCase(conversationId))
            .thenReturn(DeleteConversationUseCase.Result.Error(errorType = "SQLiteException"))
        advanceUntilIdle()

        // When
        chatViewModel.onDeleteConfirmed(false)
        advanceUntilIdle()

        // Then - the conversation still exists, so navigating away would strand the user
        verify(navigationHandler, never()).navigateUp()
    }

    @Test
    fun `a failed delete is told and the user stays in the chat`() = runTest {
        // Given
        whenever(deleteConversationUseCase(conversationId))
            .thenReturn(DeleteConversationUseCase.Result.Error(errorType = "SQLiteException"))
        advanceUntilIdle()
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { chatViewModel.transientMessages.collect { told += it } }

        // When
        chatViewModel.onDeleteConfirmed(false)
        advanceUntilIdle()

        // Then
        assertEquals(listOf(R.string.error_conversation_delete_failed), told)
        verify(navigationHandler, never()).navigateUp()
        collector.cancel()
    }

    // Read receipts
    //
    // Regression cover for a bug that marked the whole conversation READ on open, our own
    // messages included: "is this mine" was decided by comparing `Message.senderId` - a DID -
    // against `User.id`, a local `user_<timestamp>` that matches no DID at all, so the "only
    // theirs" filter kept everything.

    @Test
    fun `marks only the other side's messages as read`() = runTest {
        // Given - one message from each side, told apart only by their DIDs
        // Drain the shared ViewModel from setup() against its own (message-free) stubs first.
        // Its flows complete, so re-stubbing below only reaches the ViewModel built after it, and
        // the read use case sees exactly one caller.
        advanceUntilIdle()

        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            windowFlowOf(
                listOf(
                    didMessage(id = "theirs", senderId = OTHER_DID, status = MessageStatus.DELIVERED),
                    didMessage(id = "ours", senderId = OWN_DID, status = MessageStatus.SENT),
                ),
            ),
        )
        createViewModel()

        // When
        advanceUntilIdle()

        // Then
        val params = argumentCaptor<MarkMessagesAsReadParams>()
        verify(markMessagesAsReadUseCase).invoke(params.capture())
        assertEquals(listOf("theirs"), params.firstValue.messageIds)
        assertEquals(conversationId, params.firstValue.conversationId)
    }

    @Test
    fun `never marks our own messages as read when every message is ours`() = runTest {
        // Given - a conversation we have only talked into
        // Drain the shared ViewModel from setup() against its own (message-free) stubs first.
        // Its flows complete, so re-stubbing below only reaches the ViewModel built after it, and
        // the read use case sees exactly one caller.
        advanceUntilIdle()

        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            windowFlowOf(
                listOf(
                    didMessage(id = "ours_1", senderId = OWN_DID, status = MessageStatus.SENT),
                    didMessage(id = "ours_2", senderId = OWN_DID, status = MessageStatus.SENDING),
                ),
            ),
        )
        createViewModel()

        // When
        advanceUntilIdle()

        // Then - nothing of ours may be touched; a SENT message reading "READ" is the bug
        verifyNoInteractions(markMessagesAsReadUseCase)
    }

    @Test
    fun `does not re-mark messages that are already read`() = runTest {
        // Given - their history is read through, and this runs on every emission of the flow
        // Drain the shared ViewModel from setup() against its own (message-free) stubs first.
        // Its flows complete, so re-stubbing below only reaches the ViewModel built after it, and
        // the read use case sees exactly one caller.
        advanceUntilIdle()

        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            windowFlowOf(
                listOf(
                    didMessage(id = "old", senderId = OTHER_DID, status = MessageStatus.READ),
                    didMessage(id = "new", senderId = OTHER_DID, status = MessageStatus.DELIVERED),
                ),
            ),
        )
        createViewModel()

        // When
        advanceUntilIdle()

        // Then - only the one that actually changed
        val params = argumentCaptor<MarkMessagesAsReadParams>()
        verify(markMessagesAsReadUseCase).invoke(params.capture())
        assertEquals(listOf("new"), params.firstValue.messageIds)
    }

    // New messages divider

    @Test
    fun `reads the first unread message and the count before the chat marks them read`() = runTest {
        advanceUntilIdle()
        val window = listOf(
            didMessage(id = "old", senderId = OTHER_DID, status = MessageStatus.READ),
            didMessage(id = "first", senderId = OTHER_DID, status = MessageStatus.DELIVERED),
            didMessage(id = "ours", senderId = OWN_DID, status = MessageStatus.SENT),
            didMessage(id = "second", senderId = OTHER_DID, status = MessageStatus.DELIVERED),
        )
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 2)))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(window))
        lateinit var vm: ChatViewModel
        var anchorWhenMarked: UnreadAnchor? = null
        whenever(markMessagesAsReadUseCase.invoke(any())).thenAnswer { anchorWhenMarked = vm.uiState.value.unreadAnchor }
        vm = createViewModel()

        advanceUntilIdle()

        assertEquals(UnreadAnchor("first", 2), anchorWhenMarked)
        assertEquals(UnreadAnchor("first", 2), vm.uiState.value.unreadAnchor)
    }

    @Test
    fun `has no unread anchor when nothing is unread or the chat was only marked unread by hand`() = runTest {
        advanceUntilIdle()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(markedUnread = true)))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            windowFlowOf(listOf(didMessage(id = "read", senderId = OTHER_DID, status = MessageStatus.READ), didMessage(id = "ours", senderId = OWN_DID))),
        )
        val vm = createViewModel()

        advanceUntilIdle()

        assertNull(vm.uiState.value.unreadAnchor)
    }

    @Test
    fun `opens the window around the first unread message when the unread run is longer than the window`() = runTest {
        advanceUntilIdle()
        val all = (1..500).map { didMessage(id = "m%03d".format(it), senderId = OTHER_DID, status = if (it <= 100) MessageStatus.READ else MessageStatus.DELIVERED).copy(timestamp = it * 1000L) }
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 400)))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenAnswer { call ->
            call.getArgument<kotlinx.coroutines.flow.Flow<Int>>(1).map { size -> MessageWindow(all.takeLast(size), hasOlder = all.size > size) }
        }
        whenever(getChatMessagesUseCase.firstUnreadId(conversationId, OWN_DID)).thenReturn("m101")
        whenever(getChatMessagesUseCase.positionOf(eq(conversationId), any())).thenAnswer { call ->
            all.size - 1 - all.indexOfFirst { it.id == call.getArgument<String>(1) }
        }
        val vm = createViewModel()

        advanceUntilIdle()

        assertEquals(UnreadAnchor("m101", 400), vm.uiState.value.unreadAnchor)
        assertTrue(vm.uiState.value.messages.any { it.id == "m101" })
    }

    @Test
    fun `sets no unread anchor when the first unread message is gone or too far back to hold`() = runTest {
        // position of m101 in a history of 1000 needs 1000 rows, past the 600 an open at the unread will load
        val cases = mapOf("gone" to null, "too far" to 899)
        cases.forEach { (_, position) ->
            advanceUntilIdle()
            val all = (1..1000).map { didMessage(id = "m%04d".format(it), senderId = OTHER_DID, status = if (it <= 100) MessageStatus.READ else MessageStatus.DELIVERED).copy(timestamp = it * 1000L) }
            whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 900)))
            whenever(getChatMessagesUseCase(eq(conversationId), any())).thenAnswer { call ->
                call.getArgument<kotlinx.coroutines.flow.Flow<Int>>(1).map { size -> MessageWindow(all.takeLast(size), hasOlder = all.size > size) }
            }
            whenever(getChatMessagesUseCase.firstUnreadId(conversationId, OWN_DID)).thenReturn("m0101")
            whenever(getChatMessagesUseCase.positionOf(eq(conversationId), any())).thenReturn(position)
            val vm = createViewModel()

            advanceUntilIdle()

            assertNull(vm.uiState.value.unreadAnchor)
            assertEquals(ChatWindow.WINDOW_PAGE, vm.uiState.value.messages.size)
        }
    }

    @Test
    fun `marks nothing while our own DID is still unknown`() = runTest {
        // Given - a group whose participant list has not named us yet
        // Drain the shared ViewModel from setup() against its own (message-free) stubs first.
        // Its flows complete, so re-stubbing below only reaches the ViewModel built after it, and
        // the read use case sees exactly one caller.
        advanceUntilIdle()

        val conversationWithoutUs = didConversation().copy(
            participants = listOf(
                Participant(
                    userId = OTHER_DID,
                    displayName = "Alice Johnson",
                    avatarUrl = null,
                    role = ParticipantRole.MEMBER,
                    joinedAt = 0L,
                    isCurrentUser = false,
                ),
            ),
        )
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(conversationWithoutUs))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            windowFlowOf(listOf(didMessage(id = "unattributable", senderId = OWN_DID))),
        )
        createViewModel()

        // When
        advanceUntilIdle()

        // Then - with nothing to compare against, marking nothing beats marking everything
        verifyNoInteractions(markMessagesAsReadUseCase)
    }

    @Test
    fun `in a group, marks the peer's message read and leaves our own group-DID message alone`() = runTest {
        // Given - a group, where our DID is a per-group pairwise DID rather than the one-to-one
        // one. `Message.senderId` carries exactly that, so nothing else in the app can stand in
        // for it: the local User.id matches neither DID, and our one-to-one DID matches no
        // message in this conversation.
        advanceUntilIdle()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(groupConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(
            windowFlowOf(
                listOf(
                    didMessage(id = "peer", senderId = PEER_GROUP_DID, status = MessageStatus.DELIVERED),
                    didMessage(id = "ours", senderId = OWN_GROUP_DID, status = MessageStatus.SENT),
                ),
            ),
        )
        createViewModel()

        // When
        advanceUntilIdle()

        // Then - only the peer's, and our SENT message keeps its status
        val params = argumentCaptor<MarkMessagesAsReadParams>()
        verify(markMessagesAsReadUseCase).invoke(params.capture())
        assertEquals(listOf("peer"), params.firstValue.messageIds)
    }

    @Test
    fun `marks nothing read while the chat is stopped and what arrived once it is on screen again`() = runTest {
        // Given - the chat is open and its window is empty
        advanceUntilIdle()
        val window = MutableStateFlow(MessageWindow(emptyList(), hasOlder = false))
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(window)
        val vm = createViewModel()
        advanceUntilIdle()

        // When - the screen goes off, and a message arrives: its timer must not start unseen
        vm.onScreenStopped()
        window.value = MessageWindow(listOf(didMessage(id = "theirs", senderId = OTHER_DID, status = MessageStatus.DELIVERED)), hasOlder = false)
        advanceUntilIdle()

        // Then
        verifyNoInteractions(markMessagesAsReadUseCase)

        // When - the chat is on screen again
        vm.onScreenStarted()
        advanceUntilIdle()

        // Then - the message is read now
        val params = argumentCaptor<MarkMessagesAsReadParams>()
        verify(markMessagesAsReadUseCase).invoke(params.capture())
        assertEquals(listOf("theirs"), params.firstValue.messageIds)
    }

    @Test
    fun `in a group, our own group DID is what own-message detection uses`() = runTest {
        // Given
        advanceUntilIdle()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(groupConversation()))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(emptyList()))
        val viewModel = createViewModel()

        // When
        advanceUntilIdle()
        val state = viewModel.uiState.first()

        // Then - the group DID, not the one-to-one DID and not User.id
        assertTrue(state.isGroup)
        assertEquals(OWN_GROUP_DID, state.currentUserDid)
        assertTrue(isOwnMessage(senderId = OWN_GROUP_DID, currentUserDid = state.currentUserDid))
        assertFalse(isOwnMessage(senderId = PEER_GROUP_DID, currentUserDid = state.currentUserDid))
    }

    @Test
    fun `in a group, a member who left keeps the name on their old messages and leaves the member list`() = runTest {
        // Given - Carol left: the member list no longer names her, the group's senders still do
        advanceUntilIdle()
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(groupConversation()))
        whenever(getGroupMembersUseCase(conversationId)).thenReturn(
            flowOf(listOf(GroupMember("Current User", OWN_GROUP_DID), GroupMember("Mark Anderson", PEER_GROUP_DID))),
        )
        whenever(getGroupSendersUseCase(conversationId)).thenReturn(
            flowOf(
                listOf(
                    GroupMember("Current User", OWN_GROUP_DID),
                    GroupMember("Mark Anderson", PEER_GROUP_DID),
                    GroupMember("Carol", LEFT_GROUP_DID),
                ),
            ),
        )
        val viewModel = createViewModel()

        // When
        advanceUntilIdle()
        val state = viewModel.uiState.first()

        // Then - her messages are still signed with her name, and the member list has two
        assertEquals("Carol", state.senderNameFor(LEFT_GROUP_DID))
        assertEquals(listOf(OWN_GROUP_DID, PEER_GROUP_DID), state.members.map { it.groupDid })
    }

    // Retrying a failed message

    @Test
    fun `retry re-sends the tapped message`() = runTest {
        // Given
        whenever(resendMessageUseCase(any())).thenReturn(Result.success(ResendMessageUseCase.Outcome.SENT))
        advanceUntilIdle()

        // When - the user taps "tap to retry" on a failed bubble
        chatViewModel.onRetryMessage("failed_message_1")
        advanceUntilIdle()

        // Then
        verify(resendMessageUseCase).invoke("failed_message_1")
    }

    @Test
    fun `a failed retry is swallowed rather than raised`() = runTest {
        // Given - the resend fails again
        whenever(resendMessageUseCase(any())).thenReturn(Result.failure(IllegalStateException("still offline")))
        advanceUntilIdle()

        // When
        chatViewModel.onRetryMessage("failed_message_1")
        advanceUntilIdle()

        // Then - the row keeps rendering the message's own FAILED status, so no error state is
        // set on top of it and the user can simply tap again
        verify(resendMessageUseCase).invoke("failed_message_1")
        assertNull(chatViewModel.uiState.first().error)
    }

    @Test
    fun `a retry whose whistle open is not confirmed again is told`() = runTest {
        // Given the row stays FAILED through the wait, so only a message can say the tap counted
        whenever(resendMessageUseCase(any())).thenReturn(Result.failure(ResendMessageUseCase.WhistleOpenNotSentException()))
        advanceUntilIdle()
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { chatViewModel.transientMessages.collect { told += it } }

        // When
        chatViewModel.onRetryMessage("failed_message_1")
        advanceUntilIdle()

        // Then
        assertEquals(listOf(R.string.chat_resend_whistle_failed), told)
        collector.cancel()
    }

    @Test
    fun `a retry that fails like any ordinary send says nothing on top of the row`() = runTest {
        whenever(resendMessageUseCase(any())).thenReturn(Result.failure(IllegalStateException("still offline")))
        advanceUntilIdle()
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { chatViewModel.transientMessages.collect { told += it } }

        chatViewModel.onRetryMessage("failed_message_1")
        advanceUntilIdle()

        assertTrue(told.isEmpty())
        collector.cancel()
    }

    @Test
    fun `no log line of a failed retry carries a DID, Navia's text or a throwable`() = runTest {
        // Given - the resend fails with Navia text naming the recipient
        whenever(resendMessageUseCase(any()))
            .thenReturn(Result.failure(IllegalStateException("Packing error: unknown recipient did:key:zRecipient000")))
        advanceUntilIdle()

        LogCapture().use { log ->
            // When
            chatViewModel.onRetryMessage("failed_message_1")
            advanceUntilIdle()

            // Then - logged by type only. A debug build prints a throwable unsanitised, so none
            // is attached.
            val warnings = log.lines("ChatViewModel", Log.WARN)
            val lines = warnings.map { it.msg }
            assertTrue("Expected the failure's type in $lines", lines.contains("Retry did not deliver the message: IllegalStateException"))
            assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
            assertTrue("Expected no throwable on $warnings", warnings.all { it.throwable == null })
        }
    }

    @Test
    fun `retry ignores a blank message id`() = runTest {
        // Given
        advanceUntilIdle()

        // When
        chatViewModel.onRetryMessage("")
        advanceUntilIdle()

        // Then
        verifyNoInteractions(resendMessageUseCase)
    }

    // Attachment actions (docs/protocols/attachments.md, "On the device")

    @Test
    fun `a long press on a received item raises its export menu with what it offers`() = runTest {
        // Given
        whenever(exportAttachmentUseCase(ExportAttachmentRequest.Options(ATTACHMENT_ID)))
            .thenReturn(ExportAttachmentResult.Offered(ExportOptions(setOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE, SaveDocument("photo.jpg", "image/jpeg"))))
        advanceUntilIdle()
        val item = attachmentUi(TransferState.AVAILABLE, isOwn = false, canExport = true)

        // When
        chatViewModel.onAttachmentAction(item, AttachmentAction.EXPORT)
        advanceUntilIdle()

        // Then
        assertEquals(ExportMenuUi(item, listOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE, SaveDocument("photo.jpg", "image/jpeg")), chatViewModel.attachmentExport.state.value.menu)
    }

    @Test
    fun `an export refusal is told as a transient message`() = runTest {
        // Given - a photo whose share is refused
        whenever(exportAttachmentUseCase(ExportAttachmentRequest.Options(ATTACHMENT_ID)))
            .thenReturn(ExportAttachmentResult.Offered(ExportOptions(setOf(ExportAction.SHARE), ExportWarning.NONE)))
        whenever(exportAttachmentUseCase(ExportAttachmentRequest.HandOver(ATTACHMENT_ID, ExportAction.SHARE)))
            .thenReturn(ExportAttachmentResult.Refused(ExportRefusal.FAILED))
        advanceUntilIdle()
        val told = mutableListOf<Int>()
        val collector = launch { chatViewModel.transientMessages.collect { told += it } }
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, canExport = true), AttachmentAction.EXPORT)
        advanceUntilIdle()

        // When
        chatViewModel.attachmentExport.choose(ExportAction.SHARE)
        advanceUntilIdle()

        // Then
        assertEquals(listOf(R.string.attachment_export_share_failed), told)
        collector.cancel()
    }

    @Test
    fun `Download on a tile hands the item to the download job`() = runTest {
        // Given
        whenever(downloadAttachmentUseCase(any())).thenReturn(true)
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.REMOTE, isOwn = false), AttachmentAction.DOWNLOAD)
        advanceUntilIdle()

        // Then
        verify(downloadAttachmentUseCase).invoke(DownloadAttachmentParams(ATTACHMENT_ID))
    }

    @Test
    fun `a download the transfer layer refuses raises nothing`() = runTest {
        // Given - the item is already here, or gone
        whenever(downloadAttachmentUseCase(any())).thenReturn(false)
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.REMOTE, isOwn = false), AttachmentAction.DOWNLOAD)
        advanceUntilIdle()

        // Then - the tile shows what the row says
        assertNull(chatViewModel.uiState.first().error)
    }

    @Test
    fun `Cancel on a downloading tile stops its download`() = runTest {
        // Given
        whenever(cancelAttachmentDownloadUseCase(any())).thenReturn(true)
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.DOWNLOADING, isOwn = false), AttachmentAction.CANCEL_DOWNLOAD)
        advanceUntilIdle()

        // Then
        verify(cancelAttachmentDownloadUseCase).invoke(ATTACHMENT_ID)
    }

    @Test
    fun `a stop the transfer layer refuses raises nothing`() = runTest {
        // Given - the item settled meanwhile
        whenever(cancelAttachmentDownloadUseCase(any())).thenReturn(false)
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.DOWNLOADING, isOwn = false), AttachmentAction.CANCEL_DOWNLOAD)
        advanceUntilIdle()

        // Then - the tile shows what the row says
        assertNull(chatViewModel.uiState.first().error)
    }

    @Test
    fun `the reasons attachment messages failed reach the state as they are recorded`() = runTest {
        // Given - the transfer layer's reasons, empty at first
        val failures = MutableStateFlow<Map<String, AttachmentSendFailure>>(emptyMap())
        whenever(observeAttachmentSendFailuresUseCase()).thenReturn(failures)
        val viewModel = createViewModel()
        advanceUntilIdle()
        assertEquals(emptyMap<String, AttachmentSendFailure>(), viewModel.uiState.first().attachmentSendFailures)

        // When - a send hits the daily limit
        failures.value = mapOf(ATTACHMENT_MESSAGE_ID to AttachmentSendFailure.DAILY_LIMIT)
        advanceUntilIdle()

        // Then - the rows can put the line under that bubble
        assertEquals(mapOf(ATTACHMENT_MESSAGE_ID to AttachmentSendFailure.DAILY_LIMIT), viewModel.uiState.first().attachmentSendFailures)
    }

    @Test
    fun `Cancel under our bubble cancels the message's send`() = runTest {
        // Given
        whenever(cancelAttachmentSendUseCase(any())).thenReturn(true)
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.UPLOADING, isOwn = true), AttachmentAction.CANCEL)
        advanceUntilIdle()

        // Then
        verify(cancelAttachmentSendUseCase).invoke(ATTACHMENT_MESSAGE_ID)
    }

    @Test
    fun `Retry on a failed attachment message re-sends that message`() = runTest {
        // Given
        whenever(resendMessageUseCase(any())).thenReturn(Result.success(ResendMessageUseCase.Outcome.IN_TRANSFER))
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.FAILED, isOwn = true), AttachmentAction.RETRY)
        advanceUntilIdle()

        // Then
        verify(resendMessageUseCase).invoke(ATTACHMENT_MESSAGE_ID)
    }

    @Test
    fun `Open on a picture goes to the viewer of this conversation's item`() = runTest {
        // Given
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false), AttachmentAction.OPEN)
        advanceUntilIdle()

        // Then
        verify(navigationHandler).navigate(eq(Destinations.attachmentViewerRoute(conversationId, ATTACHMENT_ID, fromChat = true)), any())
    }

    @Test
    fun `Play on a voice note opens its player, prepares it and plays it`() = runTest {
        // Given
        val player = player()
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams(ATTACHMENT_ID, AttachmentKind.VOICE))).thenReturn(player)
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, kind = AttachmentKind.VOICE), AttachmentAction.PLAY)
        advanceUntilIdle()

        // Then
        verify(player).prepare()
        verify(player).play()
        val playback = chatViewModel.uiState.first().voicePlayback
        assertEquals(ATTACHMENT_ID, playback?.attachmentId)
        assertEquals(7_400L, playback?.durationMs)
    }

    @Test
    fun `Play on the voice note that is playing pauses it`() = runTest {
        // Given - playing
        val player = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        advanceUntilIdle()
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, kind = AttachmentKind.VOICE), AttachmentAction.PLAY)
        whenever(player.playbackState).thenReturn(Player.STATE_READY)
        whenever(player.isPlaying).thenReturn(true)

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, kind = AttachmentKind.VOICE), AttachmentAction.PLAY)

        // Then
        verify(player).pause()
        verify(closeAttachmentPlayerUseCase, never()).invoke(any())
    }

    @Test
    fun `a second voice note closes the first`() = runTest {
        // Given - one playing
        val first = player()
        val second = player()
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams(ATTACHMENT_ID, AttachmentKind.VOICE))).thenReturn(first)
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams("other_item", AttachmentKind.VOICE))).thenReturn(second)
        advanceUntilIdle()
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, kind = AttachmentKind.VOICE), AttachmentAction.PLAY)

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, kind = AttachmentKind.VOICE).copy(id = "other_item"), AttachmentAction.PLAY)

        // Then
        verify(closeAttachmentPlayerUseCase).invoke(first)
        verify(second).play()
        assertEquals("other_item", chatViewModel.uiState.first().voicePlayback?.attachmentId)
    }

    @Test
    fun `a voice note that cannot be opened says so once and shows nothing playing`() = runTest {
        // Given
        whenever(openAttachmentPlayerUseCase(any())).thenThrow(IllegalStateException("no row"))
        val messages = mutableListOf<Int>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { chatViewModel.transientMessages.collect { messages += it } }
        advanceUntilIdle()

        // When
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, kind = AttachmentKind.VOICE), AttachmentAction.PLAY)
        advanceUntilIdle()

        // Then
        assertEquals(listOf(R.string.attachment_state_unopenable), messages)
        assertNull(chatViewModel.uiState.first().voicePlayback)
        collecting.cancel()
    }

    @Test
    fun `leaving the chat closes the voice note's player`() = runTest {
        // Given - playing
        val player = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        advanceUntilIdle()
        chatViewModel.onAttachmentAction(attachmentUi(TransferState.AVAILABLE, isOwn = false, kind = AttachmentKind.VOICE), AttachmentAction.PLAY)

        // When
        chatViewModel.onCleared()

        // Then
        verify(closeAttachmentPlayerUseCase).invoke(player)
    }

    private fun player(): Player = mock<Player>().also { player ->
        whenever(player.playbackState).thenReturn(Player.STATE_BUFFERING)
        whenever(player.currentPosition).thenReturn(0L)
    }

    private fun attachmentUi(state: TransferState, isOwn: Boolean, kind: AttachmentKind = AttachmentKind.IMAGE, canExport: Boolean = false): AttachmentUi = Attachment(
        id = ATTACHMENT_ID,
        index = 0,
        kind = kind,
        mediaType = when (kind) {
            AttachmentKind.IMAGE -> "image/jpeg"
            AttachmentKind.VIDEO -> "video/mp4"
            AttachmentKind.VOICE -> "audio/mp4"
            AttachmentKind.FILE -> "application/pdf"
        },
        sniffedType = null,
        filename = null,
        size = 1_000,
        width = 1600,
        height = 1200,
        durationMs = 7_400,
        transferState = state,
        transferredBytes = 0,
        peerFetchState = null,
    ).toAttachmentUi(ATTACHMENT_MESSAGE_ID, isOwn, messageStatus = if (isOwn) MessageStatus.SENDING else MessageStatus.DELIVERED, canExport = canExport)

    // Fixtures with realistic DIDs

    /**
     * A conversation whose participants carry DIDs, which is what `Message.senderId` actually
     * holds. The generic fixture above uses `user_*` ids, which happen to make the DID/user-id
     * mix-up invisible.
     */
    private fun didConversation(): Conversation = createTestConversation().copy(
        participants = listOf(
            Participant(
                userId = OWN_DID,
                displayName = "Current User",
                avatarUrl = null,
                role = ParticipantRole.OWNER,
                joinedAt = 0L,
                isCurrentUser = true,
            ),
            Participant(
                userId = OTHER_DID,
                displayName = "Alice Johnson",
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = false,
            ),
        ),
    )

    /**
     * A group whose participants carry **per-group** pairwise DIDs — a different DID space from
     * the one-to-one conversation above, which is the whole reason `senderId` can only ever be
     * compared against this conversation's own participant.
     */
    private fun groupConversation(): Conversation = createTestConversation().copy(
        name = "Release crew",
        type = ConversationType.GROUP,
        participants = listOf(
            Participant(
                userId = OWN_GROUP_DID,
                displayName = "Current User",
                avatarUrl = null,
                role = ParticipantRole.OWNER,
                joinedAt = 0L,
                isCurrentUser = true,
            ),
            Participant(
                userId = PEER_GROUP_DID,
                displayName = "Mark Anderson",
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = false,
            ),
        ),
    )

    private fun didMessage(
        id: String,
        senderId: String,
        status: MessageStatus = MessageStatus.SENT,
    ): Message = Message(
        id = id,
        conversationId = conversationId,
        senderId = senderId,
        content = "Message body",
        timestamp = 1_000L,
        status = status,
        type = MessageType.TEXT,
    )

    // In-conversation search

    private fun searchMessage(id: String, content: String, timestamp: Long, type: MessageType = MessageType.TEXT) = Message(
        id = id,
        conversationId = conversationId,
        senderId = "user_alice",
        content = content,
        timestamp = timestamp,
        status = MessageStatus.DELIVERED,
        type = type,
    )

    /** The stored history as the keyset pages a search reads: oldest first, system notices left out, after the given message. */
    private fun stubSearchable(messages: () -> List<Message>) {
        runBlocking {
            whenever(getChatMessagesUseCase.searchablePage(any(), any(), any(), any())).thenAnswer { call ->
                val afterTimestamp = call.getArgument<Long>(1)
                val afterId = call.getArgument<String>(2)
                val limit = call.getArgument<Int>(3)
                messages()
                    .filter { it.type != MessageType.SYSTEM }
                    .sortedWith(compareBy({ it.timestamp }, { it.id }))
                    .filter { it.timestamp > afterTimestamp || (it.timestamp == afterTimestamp && it.id > afterId) }
                    .take(limit)
                    .map { SearchableMessage(it.id, it.content, it.timestamp) }
            }
        }
    }

    private suspend fun TestScope.searchViewModel(vararg messages: Message): ChatViewModel {
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(windowFlowOf(messages.toList()))
        stubSearchable { messages.toList() }
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onSearchStarted()
        return vm
    }

    @Test
    fun `search matches ignoring case and diacritics, newest first, and starts on the newest`() = runTest {
        val vm = searchViewModel(
            searchMessage("old", "Un CAFÉ s'il vous plaît", 1000),
            searchMessage("mid", "nothing here", 2000),
            searchMessage("new", "cafe time", 3000),
        )

        vm.onSearchQueryChanged("cafe")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(listOf("new", "old"), state.searchMatchIds)
        assertEquals(0, state.searchIndex)
        assertEquals("new", state.currentSearchMatchId)
        assertEquals("The list is sent to the newest match", "new", state.scrollToMessageId)
    }

    @Test
    fun `search waits for typing to pause`() = runTest {
        val vm = searchViewModel(searchMessage("a", "hello", 1000))

        vm.onSearchQueryChanged("hel")
        testDispatcher.scheduler.advanceTimeBy(InChatSearch.SEARCH_DEBOUNCE_MS - 1)
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.searchMatchIds.isEmpty())

        testDispatcher.scheduler.advanceTimeBy(1)
        testDispatcher.scheduler.runCurrent()
        assertEquals(listOf("a"), vm.uiState.value.searchMatchIds)
    }

    @Test
    fun `search skips system notices and finds nothing for a blank query`() = runTest {
        val vm = searchViewModel(
            searchMessage("sys", "Messages are end-to-end encrypted", 1000, MessageType.SYSTEM),
            searchMessage("a", "encrypted note", 2000),
        )

        vm.onSearchQueryChanged("encrypted")
        advanceUntilIdle()
        assertEquals(listOf("a"), vm.uiState.value.searchMatchIds)

        vm.onSearchQueryChanged("   ")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.searchMatchIds.isEmpty())
        assertFalse(vm.uiState.value.searchHasNoResults)
    }

    @Test
    fun `search reports no results only once the query has been searched`() = runTest {
        val vm = searchViewModel(searchMessage("a", "hello", 1000))

        vm.onSearchQueryChanged("zzz")
        assertFalse("Still debouncing", vm.uiState.value.searchHasNoResults)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.searchHasNoResults)
        assertNull(vm.uiState.value.currentSearchMatchId)
    }

    @Test
    fun `older and newer stop at the ends and scroll to each match`() = runTest {
        val vm = searchViewModel(
            searchMessage("m1", "x", 1000),
            searchMessage("m2", "x", 2000),
            searchMessage("m3", "x", 3000),
        )
        vm.onSearchQueryChanged("x")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.canSearchNewer)

        vm.onSearchNewer()
        assertEquals(0, vm.uiState.value.searchIndex)

        vm.onSearchOlder()
        assertEquals("m2", vm.uiState.value.currentSearchMatchId)
        assertEquals("m2", vm.uiState.value.scrollToMessageId)
        vm.onSearchOlder()
        assertEquals("m1", vm.uiState.value.currentSearchMatchId)
        assertFalse(vm.uiState.value.canSearchOlder)

        vm.onSearchOlder()
        assertEquals(2, vm.uiState.value.searchIndex)

        vm.onSearchNewer()
        assertEquals("m2", vm.uiState.value.currentSearchMatchId)
    }

    @Test
    fun `leaving search clears the query, the matches and the scroll target`() = runTest {
        val vm = searchViewModel(searchMessage("a", "hello", 1000))
        vm.onSearchQueryChanged("hello")
        advanceUntilIdle()

        vm.onSearchClosed()

        val state = vm.uiState.value
        assertFalse(state.isSearching)
        assertEquals("", state.searchQuery)
        assertEquals("", state.searchedQuery)
        assertTrue(state.searchMatchIds.isEmpty())
        assertNull(state.scrollToMessageId)
    }

    @Test
    fun `SEARCH from the header menu opens search and closes the menu`() = runTest {
        advanceUntilIdle()
        chatViewModel.onMoreOptions()

        chatViewModel.onChatMenuActionClicked(ChatMenuAction.SEARCH)

        val state = chatViewModel.uiState.value
        assertTrue(state.isSearching)
        assertFalse(state.showChatMenu)
    }

    @Test
    fun `closing search after typing leaves no scroll target and no matches`() = runTest {
        val vm = searchViewModel(searchMessage("a", "hello", 1000))
        vm.onSearchQueryChanged("hello")
        vm.onSearchClosed()
        advanceUntilIdle()

        assertNull(vm.uiState.value.scrollToMessageId)
        assertTrue(vm.uiState.value.searchMatchIds.isEmpty())
    }

    @Test
    fun `typing again within the debounce keeps the first query from landing`() = runTest {
        val vm = searchViewModel(searchMessage("a", "hello", 1000))

        vm.onSearchQueryChanged("hel")
        testDispatcher.scheduler.advanceTimeBy(InChatSearch.SEARCH_DEBOUNCE_MS - 50)
        vm.onSearchQueryChanged("hell")
        testDispatcher.scheduler.advanceTimeBy(60)
        testDispatcher.scheduler.runCurrent()
        assertTrue("The first query's deadline has passed", vm.uiState.value.searchMatchIds.isEmpty())

        advanceUntilIdle()
        assertEquals(listOf("a"), vm.uiState.value.searchMatchIds)
        assertEquals("hell", vm.uiState.value.searchedQuery)
    }

    @Test
    fun `a trailing space does not change what is found`() = runTest {
        val vm = searchViewModel(searchMessage("a", "hello world", 1000))

        vm.onSearchQueryChanged("hello ")
        advanceUntilIdle()

        assertEquals(listOf("a"), vm.uiState.value.searchMatchIds)
        assertFalse(vm.uiState.value.searchHasNoResults)

        vm.onSearchQueryChanged("zzz ")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.searchHasNoResults)
    }

    @Test
    fun `a message arriving mid-search is counted and the current match stays put`() = runTest {
        val flow = MutableStateFlow(
            listOf(searchMessage("m1", "x", 1000), searchMessage("m2", "x", 2000)),
        )
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(flow.map { MessageWindow(it, hasOlder = false) })
        stubSearchable { flow.value }
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onSearchStarted()
        vm.onSearchQueryChanged("x")
        advanceUntilIdle()
        vm.onSearchOlder()
        assertEquals("m1", vm.uiState.value.currentSearchMatchId)

        flow.value = flow.value + searchMessage("m3", "x", 3000)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(listOf("m3", "m2", "m1"), state.searchMatchIds)
        assertEquals("The current match is the same message", "m1", state.currentSearchMatchId)

        flow.value = flow.value.filterNot { it.id == "m1" }
        advanceUntilIdle()
        assertEquals(listOf("m3", "m2"), vm.uiState.value.searchMatchIds)
        assertNotNull("Falls back to a match that still exists", vm.uiState.value.currentSearchMatchId)
    }

    private companion object {
        /** Our pairwise DID in the conversation - what we send under. */
        const val OWN_DID = "did:peer:2.Ez6LSpSelf"

        const val OTHER_DID = "did:peer:2.Ez6LSpAlice"

        /** Our DID inside a group is a different pairwise DID from the one-to-one one. */
        const val OWN_GROUP_DID = "did:peer:2.Ez6LSpSelfInGroup"

        const val PEER_GROUP_DID = "did:peer:2.Ez6LSpMarkInGroup"

        /** A member who left the group: still a sender of old messages, no longer a member. */
        const val LEFT_GROUP_DID = "did:peer:2.Ez6LSpCarolLeftGroup"

        /** An attachment item and the message it belongs to, for the tile actions. */
        const val ATTACHMENT_ID = "item_1"
        const val ATTACHMENT_MESSAGE_ID = "attachment_message_1"
    }
    // Windowed loading

    private fun history(count: Int, contentOf: (Int) -> String = { "text $it" }) = (1..count).map { searchMessage("m$it", contentOf(it), it * 1000L) }

    /** A stored history of [all], oldest first; the use case answers like the repository does. */
    private suspend fun givenHistory(all: List<Message>) {
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenAnswer { call ->
            call.getArgument<kotlinx.coroutines.flow.Flow<Int>>(1).map { size -> MessageWindow(all.takeLast(size), hasOlder = all.size > size) }
        }
        stubSearchable { all }
        whenever(getChatMessagesUseCase.positionOf(eq(conversationId), any())).thenAnswer { call ->
            val index = all.indexOfFirst { it.id == call.getArgument<String>(1) }
            if (index < 0) null else all.size - 1 - index
        }
    }

    @Test
    fun `the chat opens on the newest 200 messages and knows there are older ones`() = runTest {
        givenHistory(history(500))
        val vm = createViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(ChatWindow.WINDOW_PAGE, state.messages.size)
        assertEquals("m500", state.messages.last().id)
        assertEquals("m301", state.messages.first().id)
        assertTrue(state.hasOlderMessages)
        assertFalse(state.isLoadingOlder)
    }

    @Test
    fun `loadOlder grows the window by a page until the oldest message is reached`() = runTest {
        givenHistory(history(500))
        val vm = createViewModel()
        advanceUntilIdle()

        vm.loadOlder()
        assertTrue(vm.uiState.value.isLoadingOlder)
        advanceUntilIdle()
        assertEquals(400, vm.uiState.value.messages.size)
        assertTrue(vm.uiState.value.hasOlderMessages)
        assertFalse(vm.uiState.value.isLoadingOlder)

        vm.loadOlder()
        advanceUntilIdle()
        assertEquals(500, vm.uiState.value.messages.size)
        assertEquals("m1", vm.uiState.value.messages.first().id)
        assertFalse(vm.uiState.value.hasOlderMessages)

        // Nothing older: asking again changes nothing and never shows the spinner
        vm.loadOlder()
        advanceUntilIdle()
        assertEquals(500, vm.uiState.value.messages.size)
        assertFalse(vm.uiState.value.isLoadingOlder)
    }

    @Test
    fun `asking for older messages twice before the first page lands loads one page`() = runTest {
        givenHistory(history(1000))
        val vm = createViewModel()
        advanceUntilIdle()

        vm.loadOlder()
        vm.loadOlder()
        vm.loadOlder()
        advanceUntilIdle()

        assertEquals(400, vm.uiState.value.messages.size)
    }

    @Test
    fun `a short history has no older messages and loadOlder does nothing`() = runTest {
        givenHistory(history(20))
        val vm = createViewModel()
        advanceUntilIdle()

        vm.loadOlder()
        advanceUntilIdle()

        assertEquals(20, vm.uiState.value.messages.size)
        assertFalse(vm.uiState.value.hasOlderMessages)
        assertFalse(vm.uiState.value.isLoadingOlder)
    }

    @Test
    fun `jumping to a message in the window scrolls at once without growing it`() = runTest {
        givenHistory(history(500))
        val vm = createViewModel()
        advanceUntilIdle()

        vm.jumpToMessage("m450")

        assertEquals("m450", vm.uiState.value.scrollToMessageId)
        assertEquals(ChatWindow.WINDOW_PAGE, vm.uiState.value.messages.size)
    }

    @Test
    fun `jumping to a quoted message older than the window grows the window, then sets the scroll target`() = runTest {
        givenHistory(history(1000))
        val vm = createViewModel()
        advanceUntilIdle()
        assertNull(vm.uiState.value.messages.firstOrNull { it.id == "m100" })

        vm.jumpToMessage("m100")
        // Waiting for the window to reach it: the target is not set before the message is there
        assertNull(vm.uiState.value.scrollToMessageId)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.messages.any { it.id == "m100" })
        assertEquals("m100", state.scrollToMessageId)
        assertFalse(state.isJumping)
        assertFalse(state.isLoadingOlder)
        // 900 newer plus the target plus some context, in whole pages
        assertEquals(1000, state.messages.size)
    }

    @Test
    fun `jumping to a message that was deleted leaves the list and the window alone`() = runTest {
        givenHistory(history(500))
        val vm = createViewModel()
        advanceUntilIdle()

        vm.jumpToMessage("deleted-original")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertNull(state.scrollToMessageId)
        assertFalse(state.isJumping)
        assertEquals(ChatWindow.WINDOW_PAGE, state.messages.size)
    }

    /** A stored history of [all] whose windows wider than the first page land only once [gate] opens. */
    private suspend fun givenHistoryHoldingWiderWindows(all: List<Message>, gate: CompletableDeferred<Unit>) {
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenAnswer { call ->
            call.getArgument<kotlinx.coroutines.flow.Flow<Int>>(1).map { size ->
                if (size > ChatWindow.WINDOW_PAGE) gate.await()
                MessageWindow(all.takeLast(size), hasOlder = all.size > size)
            }
        }
        stubSearchable { all }
        whenever(getChatMessagesUseCase.positionOf(eq(conversationId), any())).thenAnswer { call ->
            val index = all.indexOfFirst { it.id == call.getArgument<String>(1) }
            if (index < 0) null else all.size - 1 - index
        }
    }

    /** Starts a jump to a match older than the window, with the search open, and leaves it waiting for its window. */
    private suspend fun TestScope.startAJumpWaitingForItsWindow(gate: CompletableDeferred<Unit>): ChatViewModel {
        givenHistoryHoldingWiderWindows(history(1000), gate)
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onSearchStarted()
        vm.jumpToMessage("m100")
        runCurrent()
        assertTrue(vm.uiState.value.isJumping)
        return vm
    }

    private fun TestScope.assertTheWindowThatLandsScrollsNowhere(vm: ChatViewModel, gate: CompletableDeferred<Unit>) {
        assertFalse(vm.uiState.value.isJumping)
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.messages.any { it.id == "m100" })
        assertNull(vm.uiState.value.scrollToMessageId)
        assertFalse(vm.uiState.value.isJumping)
    }

    @Test
    fun `closing the search drops a jump to a match that is still waiting for its window`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = startAJumpWaitingForItsWindow(gate)

        vm.onSearchClosed()

        assertTheWindowThatLandsScrollsNowhere(vm, gate)
    }

    @Test
    fun `emptying the query drops a jump that is still waiting for its window`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = startAJumpWaitingForItsWindow(gate)

        vm.onSearchQueryChanged("")

        assertTheWindowThatLandsScrollsNowhere(vm, gate)
    }

    @Test
    fun `a new query drops a jump that is still waiting for its window`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = startAJumpWaitingForItsWindow(gate)

        vm.onSearchQueryChanged("no such word")

        assertTheWindowThatLandsScrollsNowhere(vm, gate)
    }

    @Test
    fun `search finds matches older than the window and scrolls to the newest one after loading it`() = runTest {
        givenHistory(history(1000) { if (it == 40 || it == 900) "the needle $it" else "text $it" })
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onSearchStarted()

        vm.onSearchQueryChanged("needle")
        advanceUntilIdle()

        // Both matches count, though m900 is the only one in the window's reach at first
        assertEquals(listOf("m900", "m40"), vm.uiState.value.searchMatchIds)
        assertEquals("m900", vm.uiState.value.scrollToMessageId)

        vm.onSearchOlder()
        advanceUntilIdle()

        assertEquals("m40", vm.uiState.value.currentSearchMatchId)
        assertTrue(vm.uiState.value.messages.any { it.id == "m40" })
        assertEquals("m40", vm.uiState.value.scrollToMessageId)
    }

    @Test
    fun `opening a chat whose unread messages reach past the window marks the whole conversation read`() = runTest {
        givenHistory(history(500))
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 500)))
        createViewModel()

        advanceUntilIdle()

        val params = argumentCaptor<MarkMessagesAsReadParams>()
        verify(markMessagesAsReadUseCase, org.mockito.Mockito.atLeastOnce()).invoke(params.capture())
        assertTrue(params.firstValue.wholeConversation)
    }

    @Test
    fun `a chat that holds its whole history marks only the messages it shows`() = runTest {
        givenHistory(history(20))
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 20)))
        createViewModel()

        advanceUntilIdle()

        val params = argumentCaptor<MarkMessagesAsReadParams>()
        verify(markMessagesAsReadUseCase, org.mockito.Mockito.atLeastOnce()).invoke(params.capture())
        assertFalse(params.firstValue.wholeConversation)
        assertEquals(20, params.firstValue.messageIds.size)
    }

    @Test
    fun `a quote of an original older than the window can be tapped and jumps to it, a deleted one cannot`() = runTest {
        val all = history(1000).map {
            when (it.id) {
                "m100" -> it.copy(wireId = "wire-100")
                "m900" -> it.copy(replyTo = ReplyTo("wire-100", "user_alice", ReplyKind.TEXT, "text 100"))
                "m901" -> it.copy(replyTo = ReplyTo("gone", "user_alice", ReplyKind.TEXT, "deleted text"))
                else -> it
            }
        }
        givenHistory(all)
        whenever(getChatMessagesUseCase.resolveQuoted(eq(conversationId), any())).thenAnswer { call ->
            call.getArgument<Collection<MessageRef>>(1).mapNotNull { ref -> all.firstOrNull { it.ref == ref }?.let { ref to it.id } }.toMap()
        }
        val vm = createViewModel()
        advanceUntilIdle()

        // The same rows the screen builds from this state: the quote is available only for the stored original
        val state = vm.uiState.value
        assertEquals(mapOf(MessageRef("user_alice", "wire-100") to "m100"), state.olderQuoted)
        val rows = withDatePattern { buildChatRows(state.sortedMessages, OWN_DID, olderQuoted = state.olderQuoted) }
        val tappable = rows.filterIsInstance<ChatRow.MessageRow>().first { it.id == "m900" }.quote!!
        val deleted = rows.filterIsInstance<ChatRow.MessageRow>().first { it.id == "m901" }.quote!!
        assertTrue(tappable.available)
        assertFalse(deleted.available)

        // The tap goes through the quote's target id into the jump
        vm.jumpToMessage(tappable.targetId)
        advanceUntilIdle()
        assertEquals("m100", vm.uiState.value.scrollToMessageId)
        assertTrue(vm.uiState.value.messages.any { it.id == "m100" })
    }

    @Test
    fun `a window that is all read with older messages unread still marks the whole conversation`() = runTest {
        givenHistory(history(500).map { it.copy(status = MessageStatus.READ) })
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 50)))
        createViewModel()

        advanceUntilIdle()

        val params = argumentCaptor<MarkMessagesAsReadParams>()
        verify(markMessagesAsReadUseCase, org.mockito.Mockito.atLeastOnce()).invoke(params.capture())
        assertTrue(params.firstValue.wholeConversation)
        assertTrue(params.firstValue.messageIds.isEmpty())
    }

    @Test
    fun `a window that is all read with nothing unread marks nothing`() = runTest {
        givenHistory(history(500).map { it.copy(status = MessageStatus.READ) })
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 0)))
        createViewModel()

        advanceUntilIdle()

        verifyNoInteractions(markMessagesAsReadUseCase)
    }

    @Test
    fun `a count with no unread message behind it is counted again, and nothing is reported as read`() = runTest {
        for (messages in listOf(history(20).map { it.copy(status = MessageStatus.READ) }, emptyList())) {
            clearInvocations(markMessagesAsReadUseCase)
            givenHistory(messages)
            whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(unreadCount = 3)))
            createViewModel()

            advanceUntilIdle()

            verify(markMessagesAsReadUseCase).invoke(MarkMessagesAsReadParams(conversationId, emptyList(), wholeConversation = false))
        }
    }

    @Test
    fun `a chat marked unread by hand that is empty here is not reported as read`() = runTest {
        givenHistory(emptyList())
        whenever(getConversationByIdUseCase(conversationId)).thenReturn(flowOf(didConversation().copy(markedUnread = true)))
        createViewModel()

        advanceUntilIdle()

        verifyNoInteractions(markMessagesAsReadUseCase)
    }

    @Test
    fun `search reads a long history in pages and keeps only the matches`() = runTest {
        givenHistory(history(4500) { if (it == 7 || it == 4400) "the needle $it" else "text $it" })
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onSearchStarted()

        vm.onSearchQueryChanged("needle")
        advanceUntilIdle()

        assertEquals(listOf("m4400", "m7"), vm.uiState.value.searchMatchIds)
        // 4500 rows in pages of 2000: 2000, 2000, 500
        verify(getChatMessagesUseCase, org.mockito.Mockito.times(3)).searchablePage(eq(conversationId), any(), any(), eq(InChatSearch.SEARCH_PAGE))
    }

    @Test
    fun `a search whose scan fails is told and shows no results`() = runTest {
        givenHistory(history(10) { "text $it" })
        val vm = createViewModel()
        advanceUntilIdle()
        runBlocking {
            whenever(getChatMessagesUseCase.searchablePage(any(), any(), any(), any())).thenThrow(IllegalStateException("database closed"))
        }
        vm.onSearchStarted()
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { vm.transientMessages.collect { told += it } }

        vm.onSearchQueryChanged("needle")
        advanceUntilIdle()

        // The bar must not read "no results" for a scan that did not finish
        assertEquals(listOf(R.string.chat_search_failed), told)
        assertEquals("", vm.uiState.value.searchedQuery)
        assertTrue(vm.uiState.value.searchMatchIds.isEmpty())
        collector.cancel()
    }

    @Test
    fun `a status change inside the window does not scan the history again, a new message does`() = runTest {
        val flow = MutableStateFlow(listOf(searchMessage("m1", "needle", 1000), searchMessage("m2", "x", 2000)))
        whenever(getChatMessagesUseCase(eq(conversationId), any())).thenReturn(flow.map { MessageWindow(it, hasOlder = false) })
        stubSearchable { flow.value }
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onSearchStarted()
        vm.onSearchQueryChanged("needle")
        advanceUntilIdle()
        val scans = { org.mockito.Mockito.mockingDetails(getChatMessagesUseCase).invocations.count { it.method.name == "searchablePage" } }
        val before = scans()

        flow.value = flow.value.map { if (it.id == "m2") it.copy(status = MessageStatus.READ) else it }
        advanceUntilIdle()
        assertEquals(before, scans())

        flow.value = flow.value + searchMessage("m3", "needle", 3000)
        advanceUntilIdle()
        assertTrue(scans() > before)
        assertEquals(listOf("m3", "m1"), vm.uiState.value.searchMatchIds)
    }

    @Test
    fun `back at the newest message the window returns to its first size`() = runTest {
        givenHistory(history(1000))
        val vm = createViewModel()
        advanceUntilIdle()
        vm.loadOlder()
        advanceUntilIdle()
        assertEquals(400, vm.uiState.value.messages.size)

        vm.onAtLatest()
        advanceUntilIdle()

        assertEquals(ChatWindow.WINDOW_PAGE, vm.uiState.value.messages.size)
        assertTrue(vm.uiState.value.hasOlderMessages)
    }

    @Test
    fun `the window stays grown while a jump target is pending`() = runTest {
        givenHistory(history(1000))
        val vm = createViewModel()
        advanceUntilIdle()
        vm.jumpToMessage("m100")
        advanceUntilIdle()

        vm.onAtLatest()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.messages.any { it.id == "m100" })
    }
}
