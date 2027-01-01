package com.nyx.nyxchat.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.Player
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingFailure
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingResult
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingStart
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingState
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentSendUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ClassifiedPick
import com.nyx.nyxchat.domain.attachment.usecase.ClassifiedPicks
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CloseAttachmentPlayerUseCase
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
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerParams
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsParams
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetPlaybackSpeedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetVoiceRecordingPausedUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartCameraVideoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StartVoiceRecordingUseCase
import com.nyx.nyxchat.domain.attachment.usecase.StopVoiceRecordingUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.chat.usecase.MarkMessagesAsReadUseCase
import com.nyx.nyxchat.domain.chat.usecase.SendMessageUseCase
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
import com.nyx.nyxchat.domain.message.usecase.ResendMessageUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetGroupPictureUseCase
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
/**
 * The composer's hold-to-record mic (`docs/protocols/attachments.md`, "On the device"): where it is offered,
 * the press, release, cancel and tap, the recording that stops by itself or with the screen, the
 * pending note in the strip and how Send takes it alone, and every way a held draft is dropped:
 * removed, refused as gone, left behind with the screen, given way to a newer note; and a pick that
 * lands late, which gives way to the note.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelVoiceNotesTest {

    private val getChatMessagesUseCase: GetChatMessagesUseCase = mock()
    private val getConversationByIdUseCase: GetConversationByIdUseCase = mock()
    private val sendMessageUseCase: SendMessageUseCase = mock()
    private val markMessagesAsReadUseCase: MarkMessagesAsReadUseCase = mock()
    private val getGroupMembersUseCase: GetGroupMembersUseCase = mock()
    private val getGroupSendersUseCase: GetGroupSendersUseCase = mock()
    private val deleteConversationUseCase: DeleteConversationUseCase = mock()
    private val setConversationMutedUseCase: SetConversationMutedUseCase = mock()
    private val resendMessageUseCase: ResendMessageUseCase = mock()
    private val closeWhistleUseCase: CloseWhistleUseCase = mock()
    private val leaveGroupUseCase: LeaveGroupUseCase = mock()
    private val removeGroupMemberUseCase: RemoveGroupMemberUseCase = mock()
    private val renameGroupUseCase: RenameGroupUseCase = mock()
    private val setGroupPictureUseCase: SetGroupPictureUseCase = mock()
    private val profilePictures: ProfilePictureRepository = mock { on { observeOwn() } doReturn flowOf(null) }
    private val observeGroupAdminUseCase: ObserveGroupAdminUseCase = mock()
    private val newConversationRoutes: NewConversationRoutes = mock()
    private val getGroupsWeWereRemovedFromUseCase: GetGroupsWeWereRemovedFromUseCase = mock()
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
    private val observeVoiceRecordingUseCase: ObserveVoiceRecordingUseCase = mock()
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
    private val navigationHandler: NavigationHandler = mock()
    private val errorHandler: ErrorHandler = mock()

    private val testDispatcher = StandardTestDispatcher()

    /** What is stored for the peers; tests push values into it. */

    /** The recorder's state, as the repository would emit it. */
    private val recording = MutableStateFlow<VoiceRecordingState>(VoiceRecordingState.Idle)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        runBlocking {
            whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(directConversation()))
            whenever(getChatMessagesUseCase.invoke(any(), any())).thenReturn(windowFlowOf(emptyList()))
            whenever(startVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingStart.STARTED)
        }
        whenever(getGroupMembersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(getGroupSendersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(observeGroupAdminUseCase(any())).thenReturn(flowOf(GroupAdmin()))
        whenever(getGroupsWeWereRemovedFromUseCase()).thenReturn(flowOf(emptySet()))
        whenever(observeAttachmentSendFailuresUseCase()).thenReturn(flowOf(emptyMap()))
        whenever(observeVoiceRecordingUseCase()).thenReturn(recording)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(): ChatViewModel = ChatViewModel(
        getChatMessagesUseCase,
        getConversationByIdUseCase,
        sendMessageUseCase,
        markMessagesAsReadUseCase,
        getGroupMembersUseCase,
        getGroupSendersUseCase,
        deleteConversationUseCase,
        mock(),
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
        ObserveChatSetupUseCase { flowOf(null) },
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
        savedStateHandle = SavedStateHandle(mapOf("conversationId" to CONVERSATION_ID)),
    ).apply { globalErrorHandler = errorHandler }

    /** A ViewModel over a direct chat, loaded. */
    private fun TestScope.directViewModel(): ChatViewModel = viewModel().also { advanceUntilIdle() }

    /** Records and lets go, the recording handing over [draft]; returns the ViewModel holding it. */
    private suspend fun TestScope.holdingNote(draft: FakeDraft = FakeDraft()): ChatViewModel {
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        vm.onVoiceRecordReleased()
        advanceUntilIdle()
        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        return vm
    }

    /** The chip a held [draft] shows: its length, its playback id and its fitted levels. */
    private fun held(draft: FakeDraft) = PendingVoiceNote(draft.durationMs, id = draft.playbackId, waveform = fitWaveform(listOf(10, 90, 40), WAVEFORM_BARS))

    // Where the mic is offered

    @Test
    fun `should offer the mic in a direct chat whose peer receives voice notes, while the draft is empty`() = runTest {
        val vm = directViewModel()

        assertEquals(AttachmentSendAvailability.Available, vm.uiState.value.voiceAvailability)
        assertTrue(vm.uiState.value.showsVoiceRecorder)
        assertFalse(vm.uiState.value.canSendDraft)

        // When - text is typed, Send replaces the mic
        vm.updateMessageInput("hi")
        assertFalse(vm.uiState.value.showsVoiceRecorder)
        assertTrue(vm.uiState.value.canSendDraft)
    }

    @Test
    fun `should offer the mic in a direct chat whose peer has announced nothing, and not in a whistle thread`() = runTest {
        val vm = directViewModel()
        assertEquals(AttachmentSendAvailability.Available, vm.uiState.value.attachAvailability)
        assertTrue(vm.uiState.value.showsVoiceRecorder)

        // A whistle thread, as "+" is hidden there
        whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(directConversation().copy(type = ConversationType.WHISTLE, name = "Nyx Demo Desk")))
        val whistle = directViewModel()
        assertEquals(AttachmentSendAvailability.Hidden, whistle.uiState.value.voiceAvailability)
        assertFalse(whistle.uiState.value.showsVoiceRecorder)
    }

    @Test
    fun `should start nothing when the mic is not offered`() = runTest {
        whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(directConversation().copy(type = ConversationType.WHISTLE, name = "Nyx Demo Desk")))
        val vm = directViewModel()

        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        verify(startVoiceRecordingUseCase, never()).invoke()
        assertFalse(vm.uiState.value.isRecordingVoice)
    }

    @Test
    fun `should not offer the mic while a pick is still being read, and start nothing then`() = runTest {
        // Given - a document whose provider is slow to hand it over
        val vm = directViewModel()
        val classified = CompletableDeferred<ClassifiedPicks>()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).doSuspendableAnswer { classified.await() }
        vm.onDocumentsPicked(listOf(DOCUMENT))
        runCurrent()
        assertTrue(vm.uiState.value.isAddingAttachments)

        // When
        assertFalse(vm.uiState.value.showsVoiceRecorder)
        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        // Then - nothing records, and the pick joins the selection once read
        verify(startVoiceRecordingUseCase, never()).invoke()
        classified.complete(documentPicks())
        advanceUntilIdle()
        assertEquals(listOf(DOCUMENT), vm.uiState.value.pendingAttachments.map { it.sourceUri })
    }

    // Press, release, cancel

    @Test
    fun `should record on press, showing the time, and keep the note as the pending voice note on release`() = runTest {
        // Given
        val draft = FakeDraft(durationMs = 7_400)
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))

        // When - pressed
        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        // Then - recording, and the time follows the recorder
        assertTrue(vm.uiState.value.isRecordingVoice)
        assertEquals(0L, vm.voiceMeter.value.elapsedMs)
        val screen = vm.uiState.value
        recording.value = VoiceRecordingState.Recording(3_050)
        advanceUntilIdle()
        assertEquals(3_050L, vm.voiceMeter.value.elapsedMs)
        // A sample is the strip's alone: the screen's state, and so the screen, stays as it was
        assertSame(screen, vm.uiState.value)
        assertTrue(vm.uiState.value.showsVoiceRecorder)
        assertFalse(vm.uiState.value.canSendDraft)

        // When - let go
        vm.onVoiceRecordReleased()
        advanceUntilIdle()

        // Then - the note is held, Send replaces the mic, and nothing was discarded
        assertFalse(vm.uiState.value.isRecordingVoice)
        assertEquals(VoiceMeter(), vm.voiceMeter.value)
        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        assertFalse(vm.uiState.value.showsVoiceRecorder)
        assertTrue(vm.uiState.value.canSendDraft)
        assertEquals(0, draft.discarded)
    }

    @Test
    fun `should stop only once the start it follows is done, when let go at once`() = runTest {
        // Given - a start that takes its time
        val vm = directViewModel()
        val opened = CompletableDeferred<VoiceRecordingStart>()
        whenever(startVoiceRecordingUseCase.invoke()).doSuspendableAnswer { opened.await() }
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Failed(VoiceRecordingFailure.TOO_SHORT))

        // When - pressed and let go before the microphone opened
        vm.onVoiceRecordPressed()
        vm.onVoiceRecordReleased()
        advanceUntilIdle()
        verify(stopVoiceRecordingUseCase, never()).invoke()
        opened.complete(VoiceRecordingStart.STARTED)
        runCurrent()

        // Then - the stop came after the start, and the tap shows the hint
        inOrder(startVoiceRecordingUseCase, stopVoiceRecordingUseCase) {
            verify(startVoiceRecordingUseCase).invoke()
            verify(stopVoiceRecordingUseCase).invoke()
        }
        assertFalse(vm.uiState.value.isRecordingVoice)
        assertTrue(vm.uiState.value.showVoiceHoldHint)
    }

    // Lock, pause, resume

    @Test
    fun `should lock the held mic, pause and resume the one note, and send it from the bar`() = runTest {
        val draft = FakeDraft()
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())

        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        assertEquals(VoiceCapture.HELD, vm.uiState.value.voiceCapture)
        vm.onVoiceRecordLocked()
        advanceUntilIdle()
        assertEquals(VoiceCapture.LOCKED, vm.uiState.value.voiceCapture)
        vm.onVoicePauseToggled()
        advanceUntilIdle()
        assertEquals(VoiceCapture.PAUSED, vm.uiState.value.voiceCapture)
        vm.onVoicePauseToggled()
        advanceUntilIdle()
        assertEquals(VoiceCapture.LOCKED, vm.uiState.value.voiceCapture)
        recording.value = VoiceRecordingState.Recording(2_000, level = 0.25f)
        advanceUntilIdle()
        assertEquals(listOf((0.5f * MAX_LEVEL).toInt()), vm.voiceMeter.value.levels)

        vm.onVoiceRecordSent()
        advanceUntilIdle()

        inOrder(setVoiceRecordingPausedUseCase, stopVoiceRecordingUseCase, sendAttachmentsUseCase) {
            verify(setVoiceRecordingPausedUseCase).invoke(true)
            verify(setVoiceRecordingPausedUseCase).invoke(false)
            verify(stopVoiceRecordingUseCase).invoke()
            verify(sendAttachmentsUseCase).invoke(any())
        }
        assertEquals(VoiceCapture.IDLE, vm.uiState.value.voiceCapture)
        assertTrue(vm.voiceMeter.value.levels.isEmpty())
        assertNull(vm.uiState.value.pendingVoiceNote)
    }

    @Test
    fun `should lock only a mic that is held, and pause only a locked one`() = runTest {
        val vm = directViewModel()

        vm.onVoiceRecordLocked()
        vm.onVoicePauseToggled()
        advanceUntilIdle()
        assertEquals(VoiceCapture.IDLE, vm.uiState.value.voiceCapture)

        vm.onVoiceRecordPressed()
        vm.onVoicePauseToggled()
        advanceUntilIdle()

        assertEquals(VoiceCapture.HELD, vm.uiState.value.voiceCapture)
        verify(setVoiceRecordingPausedUseCase, never()).invoke(any())
    }

    @Test
    fun `should keep the note as the chip when a locked recording ends at the limit`() = runTest {
        val draft = FakeDraft(durationMs = 1_800_000)
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        vm.onVoiceRecordPressed()
        vm.onVoiceRecordLocked()
        advanceUntilIdle()

        recording.value = VoiceRecordingState.Ended(1_800_000)
        advanceUntilIdle()

        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        assertEquals(VoiceCapture.IDLE, vm.uiState.value.voiceCapture)
    }

    @Test
    fun `should keep the note as the chip when the screen stops a paused recording`() = runTest {
        val draft = FakeDraft()
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        vm.onVoiceRecordPressed()
        vm.onVoiceRecordLocked()
        vm.onVoicePauseToggled()
        advanceUntilIdle()

        vm.onScreenStopped()
        advanceUntilIdle()

        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        assertEquals(VoiceCapture.IDLE, vm.uiState.value.voiceCapture)
    }

    @Test
    fun `should discard a locked recording on delete`() = runTest {
        val vm = directViewModel()
        vm.onVoiceRecordPressed()
        vm.onVoiceRecordLocked()
        advanceUntilIdle()

        vm.onVoiceRecordCancelled()
        advanceUntilIdle()

        verify(discardVoiceRecordingUseCase).invoke()
        verify(stopVoiceRecordingUseCase, never()).invoke()
        assertEquals(VoiceCapture.IDLE, vm.uiState.value.voiceCapture)
        assertNull(vm.uiState.value.pendingVoiceNote)
    }

    @Test
    fun `should show Hold to record for a moment after a tap`() = runTest {
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Failed(VoiceRecordingFailure.TOO_SHORT))

        vm.onVoiceRecordPressed()
        vm.onVoiceRecordReleased()
        // Short of the hint's own time
        runCurrent()
        assertTrue(vm.uiState.value.showVoiceHoldHint)
        assertNull(vm.uiState.value.pendingVoiceNote)

        // The hint goes by itself
        advanceTimeBy(ChatVoice.VOICE_HOLD_HINT_MS + 1)
        assertFalse(vm.uiState.value.showVoiceHoldHint)
    }

    @Test
    fun `should discard the recording when slid away, keeping nothing`() = runTest {
        val vm = directViewModel()
        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        vm.onVoiceRecordCancelled()
        // Lifting the finger after the cancel does nothing more
        vm.onVoiceRecordReleased()
        advanceUntilIdle()

        verify(discardVoiceRecordingUseCase).invoke()
        verify(stopVoiceRecordingUseCase, never()).invoke()
        assertFalse(vm.uiState.value.isRecordingVoice)
        assertNull(vm.uiState.value.pendingVoiceNote)
        assertTrue(vm.uiState.value.showsVoiceRecorder)
    }

    @Test
    fun `should say the microphone is unavailable when it does not open, and that the item could not be prepared when the encoder does not`() = runTest {
        val vm = directViewModel()
        val toasts = collectToasts(vm)

        whenever(startVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingStart.NO_MICROPHONE)
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        whenever(startVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingStart.BUSY)
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        whenever(startVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingStart.NO_ENCODER)
        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_microphone, R.string.attachment_error_microphone, R.string.attachment_error_prepare), toasts)
        assertFalse(vm.uiState.value.isRecordingVoice)

        // A release after a failed start stops nothing
        vm.onVoiceRecordReleased()
        advanceUntilIdle()
        verify(stopVoiceRecordingUseCase, never()).invoke()
    }

    @Test
    fun `should say the item could not be prepared when the note was not finalised`() = runTest {
        val vm = directViewModel()
        val toasts = collectToasts(vm)
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Failed(VoiceRecordingFailure.NOT_PREPARED))

        vm.onVoiceRecordPressed()
        vm.onVoiceRecordReleased()
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_prepare), toasts)
        assertNull(vm.uiState.value.pendingVoiceNote)
    }

    @Test
    fun `should keep a note that ended by itself at the limit`() = runTest {
        val draft = FakeDraft(durationMs = 1_800_000)
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        // When - the recorder stopped itself
        recording.value = VoiceRecordingState.Ended(1_800_000)
        advanceUntilIdle()

        // Then
        verify(stopVoiceRecordingUseCase).invoke()
        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
    }

    @Test
    fun `should stop the recording and keep the note when the screen leaves the foreground`() = runTest {
        val draft = FakeDraft()
        val vm = directViewModel()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        vm.onScreenStopped()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isRecordingVoice)
        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        assertEquals(0, draft.discarded)
    }

    @Test
    fun `should leave the recorder alone when the screen stops with nothing recording`() = runTest {
        val vm = directViewModel()

        vm.onScreenStopped()
        advanceUntilIdle()

        verify(stopVoiceRecordingUseCase, never()).invoke()
    }

    // The pending note

    @Test
    fun `should start no second recording while a note is held`() = runTest {
        val vm = holdingNote()

        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        verify(startVoiceRecordingUseCase, times(1)).invoke()
    }

    @Test
    fun `should refuse a pick that lands while a recording runs, and keep the note on release`() = runTest {
        // Given - recording
        val draft = FakeDraft()
        val vm = directViewModel()
        val toasts = collectToasts(vm)
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(documentPicks())
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isRecordingVoice)

        // When - a pick lands, then the mic is let go
        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()
        vm.onVoiceRecordReleased()
        advanceUntilIdle()

        // Then - the note is kept alone, and the pick is what gave way
        assertEquals(emptyList<PendingAttachment>(), vm.uiState.value.pendingAttachments)
        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        assertEquals(0, draft.discarded)
        assertEquals(listOf(R.string.attachment_error_voice_alone), toasts)
    }

    @Test
    fun `should drop a camera frame that is kept only once a recording runs`() = runTest {
        // Given - the camera's frame is still being kept when the mic is pressed
        val vm = directViewModel()
        val kept = CompletableDeferred<OutgoingAttachment?>()
        whenever(keepCapturedPhotoUseCase.invoke(any())).doSuspendableAnswer { kept.await() }
        vm.onPhotoCaptured(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), rotationDegrees = 0)
        runCurrent()
        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        // When
        kept.complete(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        advanceUntilIdle()

        // Then - the frame leaves memory instead of joining the recording
        assertEquals(emptyList<PendingAttachment>(), vm.uiState.value.pendingAttachments)
        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
        assertTrue(vm.uiState.value.isRecordingVoice)
    }

    @Test
    fun `should refuse a pick that lands while a note is held`() = runTest {
        val vm = holdingNote()
        val toasts = collectToasts(vm)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(documentPicks())

        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()

        assertEquals(emptyList<PendingAttachment>(), vm.uiState.value.pendingAttachments)
        assertTrue(vm.uiState.value.pendingVoiceNote != null)
        assertEquals(listOf(R.string.attachment_error_voice_alone), toasts)
    }

    @Test
    fun `should not bring back a refused selection next to a note recorded meanwhile`() = runTest {
        // Given - a selection whose send is refused only after a note was recorded
        val draft = FakeDraft()
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(documentPicks())
        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()
        val refusal = CompletableDeferred<Message>()
        whenever(sendAttachmentsUseCase.invoke(any())).doSuspendableAnswer { refusal.await() }
        vm.sendMessage()
        runCurrent()
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(draft))
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        vm.onVoiceRecordReleased()
        advanceUntilIdle()

        // When
        refusal.completeExceptionally(AppError.ValidationError("closed", field = SendAttachmentsUseCase.FIELD_CONVERSATION))
        advanceUntilIdle()

        // Then - the note stays alone
        assertEquals(emptyList<PendingAttachment>(), vm.uiState.value.pendingAttachments)
        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        assertEquals(0, draft.discarded)
    }

    @Test
    fun `should discard the note when its chip is removed, offering the mic again`() = runTest {
        val draft = FakeDraft()
        val vm = holdingNote(draft)

        vm.onRemoveVoiceNote()

        assertEquals(1, draft.discarded)
        assertNull(vm.uiState.value.pendingVoiceNote)
        assertTrue(vm.uiState.value.showsVoiceRecorder)
    }

    @Test
    fun `should play the held note through the chat's player, by the draft's playback id`() = runTest {
        val draft = FakeDraft()
        val player = player()
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams(draft.playbackId, AttachmentKind.VOICE))).thenReturn(player)
        val vm = holdingNote(draft)

        vm.onVoiceDraftPlay()

        verify(player).prepare()
        verify(player).play()
        val playback = vm.uiState.value.voicePlayback
        assertEquals(draft.playbackId, playback?.attachmentId)
        assertEquals(vm.uiState.value.pendingVoiceNote?.id, playback?.attachmentId)
        assertEquals(7_000L, playback?.durationMs)
    }

    @Test
    fun `should close a note playing in the list when the held note is played`() = runTest {
        val draft = FakeDraft()
        val listNote = player()
        val draftNote = player()
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams("sent-1", AttachmentKind.VOICE))).thenReturn(listNote)
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams(draft.playbackId, AttachmentKind.VOICE))).thenReturn(draftNote)
        val vm = holdingNote(draft)
        vm.onAttachmentAction(sentVoice(), AttachmentAction.PLAY)

        vm.onVoiceDraftPlay()

        verify(closeAttachmentPlayerUseCase).invoke(listNote)
        assertEquals(draft.playbackId, vm.uiState.value.voicePlayback?.attachmentId)
    }

    @Test
    fun `should play the next received voice note when one ends, but not with the screen away`() = runTest {
        val first = player()
        val second = player()
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams("r1", AttachmentKind.VOICE))).thenReturn(first)
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams("r2", AttachmentKind.VOICE))).thenReturn(second)
        whenever(getChatMessagesUseCase.invoke(any(), any())).thenReturn(windowFlowOf(listOf(receivedVoice("r1", 1_000L), receivedVoice("r2", 2_000L))))
        val vm = directViewModel()
        vm.onAttachmentAction(sentVoice().copy(id = "r1"), AttachmentAction.PLAY)
        val listener = argumentCaptor<Player.Listener>().also { verify(first).addListener(it.capture()) }.firstValue

        vm.onScreenStopped()
        listener.onPlaybackStateChanged(Player.STATE_ENDED)
        verify(openAttachmentPlayerUseCase, never()).invoke(OpenAttachmentPlayerParams("r2", AttachmentKind.VOICE))

        vm.onScreenStarted()
        listener.onPlaybackStateChanged(Player.STATE_ENDED)
        assertEquals("r2", vm.uiState.value.voicePlayback?.attachmentId)
    }

    @Test
    fun `should stop a voice note that is playing when a recording starts`() = runTest {
        val playing = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(playing)
        val vm = directViewModel()
        vm.onAttachmentAction(sentVoice(), AttachmentAction.PLAY)

        vm.onVoiceRecordPressed()
        advanceUntilIdle()

        verify(closeAttachmentPlayerUseCase).invoke(playing)
        assertNull(vm.uiState.value.voicePlayback)
    }

    @Test
    fun `should seek the held note and open it playing from there`() = runTest {
        val player = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        val draft = FakeDraft()
        val vm = holdingNote(draft)

        vm.onVoiceDraftSeek(0.5f)

        verify(player).play()
        assertEquals(draft.playbackId, vm.uiState.value.voicePlayback?.attachmentId)
    }

    @Test
    fun `should play the held note at the stored speed and store the next one chosen`() = runTest {
        whenever(getPlaybackSpeedUseCase.invoke()).thenReturn(2f)
        val player = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        val vm = holdingNote()

        vm.onVoiceDraftPlay()
        vm.onVoiceSpeedCycle()

        verify(player).setPlaybackSpeed(2f)
        verify(player).setPlaybackSpeed(1f)
        verify(setPlaybackSpeedUseCase).invoke(1f)
    }

    @Test
    fun `should stop the held note playing when its chip is removed`() = runTest {
        val player = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        val vm = holdingNote()
        vm.onVoiceDraftPlay()

        vm.onRemoveVoiceNote()

        verify(closeAttachmentPlayerUseCase).invoke(player)
        assertNull(vm.uiState.value.voicePlayback)
    }

    @Test
    fun `should stop the held note playing when it is sent`() = runTest {
        val player = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
        val vm = holdingNote()
        vm.onVoiceDraftPlay()

        vm.sendMessage()
        advanceUntilIdle()

        // Closed before the send takes the file, so nothing reads it as a draft meanwhile
        inOrder(closeAttachmentPlayerUseCase, sendAttachmentsUseCase) {
            verify(closeAttachmentPlayerUseCase).invoke(player)
            verify(sendAttachmentsUseCase).invoke(any())
        }
        assertNull(vm.uiState.value.voicePlayback)
    }

    @Test
    fun `should leave a sent note that is playing alone when the held note is removed`() = runTest {
        val player = player()
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams("sent-1", AttachmentKind.VOICE))).thenReturn(player)
        val vm = holdingNote()
        vm.onAttachmentAction(sentVoice(), AttachmentAction.PLAY)

        vm.onRemoveVoiceNote()

        verify(closeAttachmentPlayerUseCase, never()).invoke(any())
        assertEquals("sent-1", vm.uiState.value.voicePlayback?.attachmentId)
    }

    @Test
    fun `should stop the held note playing when the screen goes`() = runTest {
        val player = player()
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        val vm = holdingNote()
        vm.onVoiceDraftPlay()

        vm.onCleared()

        verify(closeAttachmentPlayerUseCase).invoke(player)
    }

    @Test
    fun `should open no attach sheet while a note is held, saying a voice message goes alone`() = runTest {
        val vm = holdingNote()
        val toasts = collectToasts(vm)

        vm.onAttachClicked()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showAttachSheet)
        assertEquals(listOf(R.string.attachment_error_voice_alone), toasts)
    }

    @Test
    fun `should send the note alone with the draft as its caption, clearing the composer`() = runTest {
        // Given
        val draft = FakeDraft()
        val vm = holdingNote(draft)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
        vm.updateMessageInput("  listen to this  ")

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then
        val captor = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(captor.capture())
        assertEquals(SendAttachmentsParams(CONVERSATION_ID, OWN_DID, "listen to this", emptyList(), voiceNote = draft), captor.firstValue)
        verify(sendMessageUseCase, never()).invoke(any())
        assertNull(vm.uiState.value.pendingVoiceNote)
        assertEquals("", vm.uiState.value.messageInput)
        assertEquals(0, draft.discarded)
    }

    @Test
    fun `should clear a pending reply when the voice note is sent`() = runTest {
        val original = sentMessage().copy(id = "orig", wireId = "orig", content = "lunch?", type = MessageType.TEXT)
        whenever(getChatMessagesUseCase.invoke(any(), any())).thenReturn(windowFlowOf(listOf(original)))
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
        val vm = holdingNote()
        vm.startReply("orig")
        assertEquals("orig", vm.uiState.value.replyingTo?.id)

        vm.sendMessage()
        advanceUntilIdle()

        verify(sendAttachmentsUseCase).invoke(any())
        assertNull(vm.uiState.value.replyingTo)
    }

    @Test
    fun `should bring the note and the caption back when the send is refused`() = runTest {
        val draft = FakeDraft()
        val vm = holdingNote(draft)
        val toasts = collectToasts(vm)
        whenever(sendAttachmentsUseCase.invoke(any())).thenAnswer { throw AppError.ValidationError("closed", field = SendAttachmentsUseCase.FIELD_CONVERSATION) }
        vm.updateMessageInput("caption")

        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(held(draft), vm.uiState.value.pendingVoiceNote)
        assertEquals("caption", vm.uiState.value.messageInput)
        assertEquals(0, draft.discarded)
        assertEquals(listOf(R.string.attachment_error_not_available), toasts)
    }

    @Test
    fun `should drop a note the send found gone`() = runTest {
        val draft = FakeDraft()
        val vm = holdingNote(draft)
        whenever(sendAttachmentsUseCase.invoke(any())).thenAnswer { throw AppError.ValidationError("gone", field = SendAttachmentsUseCase.FIELD_VOICE_NOTE) }

        vm.sendMessage()
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingVoiceNote)
        assertEquals(1, draft.discarded)
    }

    @Test
    fun `should discard a refused note when a newer one is held by then, keeping the newer`() = runTest {
        // Given - the first note's send is under way
        val first = FakeDraft()
        val vm = holdingNote(first)
        val refusal = CompletableDeferred<Message>()
        whenever(sendAttachmentsUseCase.invoke(any())).doSuspendableAnswer { refusal.await() }
        vm.sendMessage()
        runCurrent()
        assertNull(vm.uiState.value.pendingVoiceNote)

        // When - a second note is recorded meanwhile, then the first is refused
        val second = FakeDraft(durationMs = 3_000)
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(second))
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        vm.onVoiceRecordReleased()
        advanceUntilIdle()
        refusal.completeExceptionally(AppError.ValidationError("closed", field = SendAttachmentsUseCase.FIELD_CONVERSATION))
        advanceUntilIdle()

        // Then
        assertEquals(1, first.discarded)
        assertEquals(0, second.discarded)
        assertEquals(held(second), vm.uiState.value.pendingVoiceNote)

        // The newer one is the one the screen holds: it goes with it
        ViewModelStore().apply { put("chat", vm) }.clear()
        assertEquals(1, second.discarded)
        assertEquals(1, first.discarded)
    }

    @Test
    fun `should discard a refused note when a recording runs by then`() = runTest {
        val draft = FakeDraft()
        val vm = holdingNote(draft)
        val refusal = CompletableDeferred<Message>()
        whenever(sendAttachmentsUseCase.invoke(any())).doSuspendableAnswer { refusal.await() }
        vm.sendMessage()
        runCurrent()
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isRecordingVoice)

        refusal.completeExceptionally(AppError.ValidationError("closed", field = SendAttachmentsUseCase.FIELD_CONVERSATION))
        advanceUntilIdle()

        assertEquals(1, draft.discarded)
        assertNull(vm.uiState.value.pendingVoiceNote)
        assertTrue(vm.uiState.value.isRecordingVoice)
    }

    // The screen goes

    @Test
    fun `should discard the held note when the screen goes`() = runTest {
        val draft = FakeDraft()
        val vm = holdingNote(draft)

        ViewModelStore().apply { put("chat", vm) }.clear()

        assertEquals(1, draft.discarded)
        verify(discardVoiceRecordingUseCase, never()).invoke()
    }

    @Test
    fun `should discard a note whose send is still under way when the screen goes`() = runTest {
        // Given - the rows are not stored yet
        val draft = FakeDraft()
        val vm = holdingNote(draft)
        val stored = CompletableDeferred<Message>()
        whenever(sendAttachmentsUseCase.invoke(any())).doSuspendableAnswer { stored.await() }
        vm.sendMessage()
        runCurrent()
        assertEquals(0, draft.discarded)

        // When
        ViewModelStore().apply { put("chat", vm) }.clear()
        advanceUntilIdle()

        // Then
        assertEquals(1, draft.discarded)
    }

    @Test
    fun `should end a recording this screen started when it goes, and discard what the stop hands over`() = runTest {
        // Given - recording, and a stop under way when the screen goes
        val draft = FakeDraft()
        val vm = directViewModel()
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        val stopped = CompletableDeferred<VoiceRecordingResult>()
        whenever(stopVoiceRecordingUseCase.invoke()).doSuspendableAnswer { stopped.await() }
        vm.onVoiceRecordReleased()
        advanceUntilIdle()

        // When
        ViewModelStore().apply { put("chat", vm) }.clear()
        stopped.complete(VoiceRecordingResult.Recorded(draft))
        advanceUntilIdle()

        // Then
        verify(discardVoiceRecordingUseCase).invoke()
        assertEquals(1, draft.discarded)
    }

    @Test
    fun `should leave the recorder alone when a screen that recorded nothing goes`() = runTest {
        val vm = directViewModel()

        ViewModelStore().apply { put("chat", vm) }.clear()

        verify(discardVoiceRecordingUseCase, never()).invoke()
    }

    private fun player(): Player = mock<Player>().also { player ->
        whenever(player.playbackState).thenReturn(Player.STATE_BUFFERING)
        whenever(player.currentPosition).thenReturn(0L)
    }

    /** A voice note already in the list, as its tile hands it to the ViewModel. */
    private fun sentVoice(): AttachmentUi = Attachment(
        id = "sent-1",
        index = 0,
        kind = AttachmentKind.VOICE,
        mediaType = "audio/mp4",
        sniffedType = null,
        filename = null,
        size = 40_000,
        width = null,
        height = null,
        durationMs = 5_000,
        transferState = TransferState.AVAILABLE,
        transferredBytes = 0,
        peerFetchState = null,
    ).toAttachmentUi("msg_sent", isOwn = false, messageStatus = MessageStatus.DELIVERED)

    /** A held draft that counts its discards. */
    private class FakeDraft(override val durationMs: Long = 7_000) : VoiceNoteDraft {
        private companion object {
            var nextId = 1
        }

        var discarded = 0
        override val waveform: ByteArray get() = byteArrayOf(10, 90, 40)
        override val paddedSize: Long = 4_096
        override val playbackId: String = "draft-${nextId++}"
        override fun discard() {
            discarded++
        }
    }

    private fun TestScope.collectToasts(viewModel: ChatViewModel): MutableList<Int> {
        val toasts = mutableListOf<Int>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.transientMessages.toList(toasts)
        }
        return toasts
    }

    private fun documentPicks() = ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), "notes.pdf", 40_000_000)), emptyList())

    private fun receivedVoice(id: String, at: Long) = Message(
        id = "message-$id",
        conversationId = CONVERSATION_ID,
        senderId = PEER_DID,
        content = "",
        timestamp = at,
        status = MessageStatus.DELIVERED,
        type = MessageType.AUDIO,
        attachments = listOf(Attachment(id, 0, AttachmentKind.VOICE, "audio/mp4", null, null, 1_000, null, null, 5_000, TransferState.AVAILABLE, 0, null)),
    )

    private fun sentMessage() = Message(
        id = "msg_1",
        conversationId = CONVERSATION_ID,
        senderId = OWN_DID,
        content = "",
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.AUDIO,
    )

    private fun directConversation(): Conversation = Conversation(
        id = CONVERSATION_ID,
        name = null,
        participants = listOf(
            Participant(OWN_DID, "Current User", null, ParticipantRole.OWNER, 0L, isCurrentUser = true),
            Participant(PEER_DID, "Alice Johnson", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val OWN_DID = "did:peer:2.Ez6LSpSelf"
        const val PEER_DID = "did:peer:2.Ez6LSpAlice"
        const val DOCUMENT = "content://com.google.android.apps.docs.storage/document/notes"
        const val CAPTURE = "nyx-capture://1"
    }
}
