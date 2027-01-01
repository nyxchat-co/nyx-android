package com.nyx.nyxchat.ui.chat

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentRefusal
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.model.VoiceNoteDraft
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingResult
import com.nyx.nyxchat.domain.attachment.model.VoiceRecordingStart
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentSendUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ClassifiedPick
import com.nyx.nyxchat.domain.attachment.usecase.ClassifiedPicks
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
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetGroupPictureUseCase
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Attachments in a whistle thread, as the source sees them in the composer (`docs/protocols/attachments.md`,
 * the attachments protocol): the attach control and the mic follow the thread's `whistle_features` record and offer
 * only what it receives, never a video and never "Send as file"; a photo goes only past the photo
 * warning before the first one, each document past its own sheet with its name choice, and a voice
 * note with its warning on its chip; and whatever the use case refuses there says "The organisation
 * doesn't accept this file".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelWhistleAttachmentsTest {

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
    private val whistleLinks = idleWhistleLinks()
    private val notices = kotlinx.coroutines.flow.MutableStateFlow<com.nyx.nyxchat.domain.whistle.model.WhistleNotice?>(null)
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
    private val navigationHandler: NavigationHandler = mock()
    private val errorHandler: ErrorHandler = mock()

    private val testDispatcher = StandardTestDispatcher()

    /** The thread's record, as the repository would emit it; tests push values into it. */
    private val record = MutableStateFlow<PeerAttachmentSupport>(PeerAttachmentSupport.Unknown)

    /** The conversation row, as the repository would emit it. */
    private val conversation = MutableStateFlow(whistle())

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        runBlocking {
            whenever(getConversationByIdUseCase.invoke(any())).thenReturn(conversation)
            whenever(getChatMessagesUseCase.invoke(any(), any())).thenReturn(windowFlowOf(emptyList()))
            whenever(hasSentWhistleImageUseCase.invoke(any())).thenReturn(false)
            whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
            whenever(startVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingStart.STARTED)
        }
        whenever(getGroupMembersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(getGroupSendersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(observeGroupAdminUseCase(any())).thenReturn(flowOf(GroupAdmin()))
        whenever(getGroupsWeWereRemovedFromUseCase()).thenReturn(flowOf(emptySet()))
        whenever(observeWhistleAttachmentSupportUseCase(any())).thenReturn(record)
        whenever(observeAttachmentSendFailuresUseCase()).thenReturn(flowOf(emptyMap()))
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
        whistleLinks,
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
    ).apply {
        globalErrorHandler = errorHandler
        readDispatcher = testDispatcher
    }

    /** A ViewModel over an active whistle thread whose record is [support], loaded. */
    private fun TestScope.whistleViewModel(support: PeerAttachmentSupport = receives(AttachmentKind.IMAGE, AttachmentKind.VOICE, AttachmentKind.FILE)): ChatViewModel {
        record.value = support
        return viewModel().also { advanceUntilIdle() }
    }

    // The link of the thread on screen

    @Test
    fun `should hold the whistle's link open while its thread is on screen`() = runTest {
        whistleViewModel()

        verify(whistleLinks).pin(CONVERSATION_ID)
    }

    @Test
    fun `should show why a message waits, and stop showing it when the link works`() = runTest {
        whenever(whistleLinks.notice(CONVERSATION_ID)).thenReturn(notices)
        val vm = whistleViewModel()
        assertEquals(null, vm.uiState.value.whistleNotice)

        notices.value = com.nyx.nyxchat.domain.whistle.model.WhistleNotice.WaitingForTor()
        advanceUntilIdle()
        assertEquals(com.nyx.nyxchat.domain.whistle.model.WhistleNotice.WaitingForTor(), vm.uiState.value.whistleNotice)

        notices.value = com.nyx.nyxchat.domain.whistle.model.WhistleNotice.Busy(1_234L)
        advanceUntilIdle()
        assertEquals(com.nyx.nyxchat.domain.whistle.model.WhistleNotice.Busy(1_234L), vm.uiState.value.whistleNotice)

        notices.value = null
        advanceUntilIdle()
        assertEquals(null, vm.uiState.value.whistleNotice)
    }

    // Gating

    @Test
    fun `should hide the attach control and the mic while the thread's record is unknown`() = runTest {
        val vm = whistleViewModel(PeerAttachmentSupport.Unknown)

        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.attachAvailability)
        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.voiceAvailability)
        assertFalse(vm.uiState.value.showsVoiceRecorder)
        verify(observeWhistleAttachmentSupportUseCase).invoke(CONVERSATION_ID)
    }

    @Test
    fun `should hide the attach control and the mic when the organisation lists no attachments`() = runTest {
        val vm = whistleViewModel(PeerAttachmentSupport.Unsupported)

        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.attachAvailability)
        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.voiceAvailability)
    }

    @Test
    fun `should offer the camera and the photos for images, the files for files and the mic for voice, each alone`() = runTest {
        // Images only: the control opens on the camera and the photos
        val vm = whistleViewModel(receives(AttachmentKind.IMAGE))
        with(vm.uiState.value) {
            assertEquals(AttachmentSendAvailability.Available, attachAvailability)
            assertTrue(offersPhotos)
            assertFalse(offersFiles)
            assertFalse(offersVideo)
            assertEquals(AttachmentSendAvailability.Hidden, voiceAvailability)
        }

        // Files only: the control opens on the files
        record.value = receives(AttachmentKind.FILE)
        advanceUntilIdle()
        with(vm.uiState.value) {
            assertEquals(AttachmentSendAvailability.Available, attachAvailability)
            assertFalse(offersPhotos)
            assertTrue(offersFiles)
            assertEquals(AttachmentSendAvailability.Hidden, voiceAvailability)
        }

        // Voice only: the mic, and no attach control
        record.value = receives(AttachmentKind.VOICE)
        advanceUntilIdle()
        with(vm.uiState.value) {
            assertEquals(AttachmentSendAvailability.Hidden, attachAvailability)
            assertEquals(AttachmentSendAvailability.Available, voiceAvailability)
            assertTrue(showsVoiceRecorder)
        }
    }

    @Test
    fun `should never offer video or send-as-file, even when the record lists video`() = runTest {
        val vm = whistleViewModel(receives(*AttachmentKind.entries.toTypedArray()))

        assertFalse(vm.uiState.value.offersVideo)
        assertFalse(vm.uiState.value.offersSendAsFile)
    }

    @Test
    fun `should follow a change of the record, without reopening the chat`() = runTest {
        // Given - nothing on record
        val vm = whistleViewModel(PeerAttachmentSupport.Unknown)
        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.attachAvailability)

        // When - the record is set
        record.value = receives(AttachmentKind.IMAGE, AttachmentKind.FILE)
        advanceUntilIdle()

        // Then
        assertEquals(AttachmentSendAvailability.Available, vm.uiState.value.attachAvailability)

        // When - the record takes attachments away again
        record.value = PeerAttachmentSupport.Unsupported
        advanceUntilIdle()

        // Then
        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.attachAvailability)
    }

    @Test
    fun `should hide both controls while the whistle is still pending`() = runTest {
        conversation.value = whistle().copy(status = ConversationStatus.PENDING)

        val vm = whistleViewModel()

        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.attachAvailability)
        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.voiceAvailability)
    }

    @Test
    fun `should refuse an animated picture from the Photo Picker and keep the still photo`() = runTest {
        // Given
        val vm = whistleViewModel()
        val toasts = toastsOf(vm)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(
            ClassifiedPicks(
                listOf(
                    ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), "IMG_1.jpg", 1_000),
                    ClassifiedPick(OutgoingAttachment(ANIMATED, AttachmentKind.IMAGE), "dance.gif", 2_000, animated = true),
                ),
                emptyList(),
            ),
        )

        // When
        vm.onPhotosPicked(listOf(PHOTO, ANIMATED))
        advanceUntilIdle()

        // Then - only the still photo is held, and the source is told why the other is not
        assertEquals(listOf(PHOTO), vm.uiState.value.pendingAttachments.map { it.sourceUri })
        assertEquals(listOf(R.string.attachment_error_not_accepted), toasts)
    }

    @Test
    fun `should hold a received still image in a whistle thread and refuse an animated one`() = runTest {
        val vm = whistleViewModel()
        val toasts = toastsOf(vm)
        whenever(keepCapturedPhotoUseCase.stage(any(), anyOrNull())).thenReturn(STILL, GIF)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(
            ClassifiedPicks(
                listOf(
                    ClassifiedPick(OutgoingAttachment(STILL, AttachmentKind.IMAGE), null, 3),
                    ClassifiedPick(OutgoingAttachment(GIF, AttachmentKind.FILE, sentAsFile = true), null, 3),
                ),
                emptyList(),
            ),
        )

        vm.onImagesReceived { listOf(ReceivedImage(byteArrayOf(1), "image/png"), ReceivedImage(byteArrayOf(2), "image/gif")) }
        advanceUntilIdle()

        assertEquals(listOf(STILL), vm.uiState.value.pendingAttachments.map { it.sourceUri })
        assertEquals(listOf(R.string.attachment_error_not_accepted), toasts)
        verify(discardCapturedPhotoUseCase).invoke(GIF)
    }

    @Test
    fun `should refuse a document where the thread takes no files`() = runTest {
        val vm = whistleViewModel(receives(AttachmentKind.IMAGE))
        val toasts = toastsOf(vm)
        holdDocument(vm, DOCUMENT, "minutes.docx")

        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        assertEquals(listOf(R.string.attachment_error_not_accepted), toasts)
    }

    @Test
    fun `should leave a photo's send-as-file off in a whistle thread`() = runTest {
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)

        vm.onSendAsFileChanged(vm.uiState.value.pendingAttachments.single(), true)

        assertFalse(vm.uiState.value.pendingAttachments.single().sendAsFile)
    }

    // The photo warning

    @Test
    fun `should show the photo warning before the first photo, and send nothing until Continue`() = runTest {
        // Given
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)
        vm.updateMessageInput("Here")

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - the warning is up and nothing left
        assertEquals(WhistleConfirmation(WhistleAttachmentWarning.PHOTO), vm.uiState.value.whistleConfirmation)
        verify(sendAttachmentsUseCase, never()).invoke(any())
        assertEquals(1, vm.uiState.value.pendingAttachments.size)

        // When - Continue
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()

        // Then - the photo goes, as a photo, with its caption
        val sent = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(sent.capture())
        assertEquals(listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE)), sent.firstValue.items)
        assertEquals("Here", sent.firstValue.caption)
        assertNull(vm.uiState.value.whistleConfirmation)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        assertEquals("", vm.uiState.value.messageInput)
    }

    @Test
    fun `should send nothing and keep the selection and the draft when the photo warning is cancelled`() = runTest {
        // Given
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)
        vm.updateMessageInput("Here")
        vm.sendMessage()
        advanceUntilIdle()

        // When
        vm.onWhistleWarningDismissed()
        advanceUntilIdle()

        // Then
        verify(sendAttachmentsUseCase, never()).invoke(any())
        assertNull(vm.uiState.value.whistleConfirmation)
        assertEquals(listOf(PHOTO), vm.uiState.value.pendingAttachments.map { it.sourceUri })
        assertEquals("Here", vm.uiState.value.messageInput)

        // And a later Continue that arrives anyway sends nothing either
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()
        verify(sendAttachmentsUseCase, never()).invoke(any())
    }

    @Test
    fun `should send a photo at once once the source has sent an image in the thread`() = runTest {
        // Given
        whenever(hasSentWhistleImageUseCase.invoke(CONVERSATION_ID)).thenReturn(true)
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - no warning
        assertNull(vm.uiState.value.whistleConfirmation)
        verify(sendAttachmentsUseCase).invoke(any())
    }

    @Test
    fun `should show the photo warning when whether a photo went out cannot be read`() = runTest {
        // Given - the thread's sent images are not readable
        whenever(hasSentWhistleImageUseCase.invoke(CONVERSATION_ID)).thenThrow(IllegalStateException("read failed"))
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - a warning too many is the safe side, and nothing goes before Continue
        assertEquals(WhistleConfirmation(WhistleAttachmentWarning.PHOTO), vm.uiState.value.whistleConfirmation)
        verify(sendAttachmentsUseCase, never()).invoke(any())
    }

    @Test
    fun `should show the photo warning once for several photos`() = runTest {
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)
        holdPhoto(vm, PHOTO_2)

        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(listOf(WhistleConfirmation(WhistleAttachmentWarning.PHOTO)), vm.uiState.value.whistleConfirmations)
    }

    @Test
    fun `should keep the warning across a rotation, as the ViewModel holds it`() = runTest {
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)
        vm.sendMessage()
        advanceUntilIdle()

        // A recreated screen reads the same state
        assertEquals(WhistleAttachmentWarning.PHOTO, vm.uiState.value.whistleConfirmation?.warning)
    }

    // Documents

    @Test
    fun `should show a sheet for the document, its name choice off, and send it as a generic name on Send`() = runTest {
        // Given
        val vm = whistleViewModel()
        holdDocument(vm, DOCUMENT, "minutes.docx")

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - the sheet names the document, with the choice off
        assertEquals(
            WhistleConfirmation(WhistleAttachmentWarning.DOCUMENT, sourceUri = DOCUMENT, displayName = "minutes.docx", keepOriginalName = false),
            vm.uiState.value.whistleConfirmation,
        )
        verify(sendAttachmentsUseCase, never()).invoke(any())

        // When - Send
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()

        // Then
        val sent = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(sent.capture())
        assertEquals(listOf(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE, keepOriginalName = false)), sent.firstValue.items)
    }

    @Test
    fun `should send the document under its picked name when the source keeps it`() = runTest {
        val vm = whistleViewModel()
        holdDocument(vm, DOCUMENT, "minutes.docx")
        vm.sendMessage()
        advanceUntilIdle()

        vm.onKeepOriginalNameChanged(true)
        assertTrue(vm.uiState.value.whistleConfirmation!!.keepOriginalName)
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()

        val sent = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(sent.capture())
        assertEquals(listOf(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE, keepOriginalName = true)), sent.firstValue.items)
    }

    @Test
    fun `should show the photo warning, then a sheet per document, each with its own choice`() = runTest {
        // Given - a photo and two documents
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)
        holdDocument(vm, DOCUMENT, "minutes.docx")
        holdDocument(vm, DOCUMENT_2, "ledger.xlsx")

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - in order: the photo, then each document
        assertEquals(
            listOf(WhistleAttachmentWarning.PHOTO, WhistleAttachmentWarning.DOCUMENT, WhistleAttachmentWarning.DOCUMENT),
            vm.uiState.value.whistleConfirmations.map { it.warning },
        )
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()
        assertEquals("minutes.docx", vm.uiState.value.whistleConfirmation?.displayName)
        vm.onKeepOriginalNameChanged(true)
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()
        assertEquals("ledger.xlsx", vm.uiState.value.whistleConfirmation?.displayName)
        assertFalse(vm.uiState.value.whistleConfirmation!!.keepOriginalName)
        verify(sendAttachmentsUseCase, never()).invoke(any())
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()

        // Then - one message, the first document's name kept and the second's not
        val sent = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase, times(1)).invoke(sent.capture())
        assertEquals(
            listOf(
                OutgoingAttachment(PHOTO, AttachmentKind.IMAGE),
                OutgoingAttachment(DOCUMENT, AttachmentKind.FILE, keepOriginalName = true),
                OutgoingAttachment(DOCUMENT_2, AttachmentKind.FILE, keepOriginalName = false),
            ),
            sent.firstValue.items,
        )
    }

    @Test
    fun `should send nothing when the second document's sheet is cancelled, and ask again from the start`() = runTest {
        // Given
        val vm = whistleViewModel()
        holdDocument(vm, DOCUMENT, "minutes.docx")
        holdDocument(vm, DOCUMENT_2, "ledger.xlsx")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onKeepOriginalNameChanged(true)
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()

        // When
        vm.onWhistleWarningDismissed()
        advanceUntilIdle()

        // Then
        verify(sendAttachmentsUseCase, never()).invoke(any())
        assertEquals(listOf(DOCUMENT, DOCUMENT_2), vm.uiState.value.pendingAttachments.map { it.sourceUri })

        // And the next Send starts with the first sheet again, its choice off
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals(
            WhistleConfirmation(WhistleAttachmentWarning.DOCUMENT, sourceUri = DOCUMENT, displayName = "minutes.docx"),
            vm.uiState.value.whistleConfirmation,
        )
    }

    @Test
    fun `should leave a pick that lands while the warnings are up for the next send`() = runTest {
        // Given
        val vm = whistleViewModel()
        holdPhoto(vm, PHOTO)
        vm.sendMessage()
        advanceUntilIdle()

        // When - a slow pick lands under the warning, then Continue
        holdDocument(vm, DOCUMENT, "minutes.docx")
        vm.onWhistleWarningConfirmed()
        advanceUntilIdle()

        // Then - what was warned about went, and the late document waits for its own sheet
        val sent = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(sent.capture())
        assertEquals(listOf(PHOTO), sent.firstValue.items.map { it.sourceUri })
        assertEquals(listOf(DOCUMENT), vm.uiState.value.pendingAttachments.map { it.sourceUri })
    }

    // Voice

    @Test
    fun `should show the voice warning with a held voice note, and only in a whistle thread`() = runTest {
        // Given
        val vm = whistleViewModel()
        assertFalse(vm.uiState.value.showsVoiceWarning)
        whenever(stopVoiceRecordingUseCase.invoke()).thenReturn(VoiceRecordingResult.Recorded(FakeDraft()))

        // When - a note is recorded and held
        vm.onVoiceRecordPressed()
        advanceUntilIdle()
        vm.onVoiceRecordReleased()
        advanceUntilIdle()

        // Then
        assertTrue(vm.uiState.value.showsVoiceWarning)

        // When - it is sent
        vm.sendMessage()
        advanceUntilIdle()

        // Then - straight away, alone, and the warning goes with it
        verify(sendAttachmentsUseCase).invoke(any())
        assertFalse(vm.uiState.value.showsVoiceWarning)
    }

    // Refusals

    @Test
    fun `should say the organisation does not accept the file for every whistle refusal, bringing the selection back`() = runTest {
        whenever(hasSentWhistleImageUseCase.invoke(CONVERSATION_ID)).thenReturn(true)
        val vm = whistleViewModel()
        val toasts = toastsOf(vm)

        AttachmentRefusal.entries.forEach { refusal ->
            holdPhoto(vm, PHOTO)
            whenever(sendAttachmentsUseCase.invoke(any())).thenAnswer { throw refusal.error() }

            vm.sendMessage()
            advanceUntilIdle()

            assertEquals(refusal.name, R.string.attachment_error_not_accepted, toasts.last())
            assertEquals(refusal.name, listOf(PHOTO), vm.uiState.value.pendingAttachments.map { it.sourceUri })
        }
    }

    // Organisation images

    @Test
    fun `should hand an organisation image to the download job only when its Download is tapped`() = runTest {
        // Given
        whenever(downloadAttachmentUseCase.invoke(any())).thenReturn(true)
        val vm = whistleViewModel()
        val image = Attachment(
            id = ORG_IMAGE,
            index = 0,
            kind = AttachmentKind.IMAGE,
            mediaType = "image/jpeg",
            sniffedType = null,
            filename = null,
            size = 2_097_152,
            width = 2048,
            height = 1536,
            durationMs = null,
            transferState = TransferState.REMOTE,
            transferredBytes = 0,
            peerFetchState = null,
        ).toAttachmentUi("org-message", isOwn = false, messageStatus = MessageStatus.DELIVERED, canExport = vm.uiState.value.canExportAttachments, isWhistle = true)
        verify(downloadAttachmentUseCase, never()).invoke(any())

        // When
        vm.onAttachmentAction(image, AttachmentAction.DOWNLOAD)
        advanceUntilIdle()

        // Then - the tap is what asks, and the tile offers nothing that would let it out
        verify(downloadAttachmentUseCase).invoke(DownloadAttachmentParams(ORG_IMAGE))
        assertFalse(AttachmentAction.EXPORT in image.actions)
    }

    // Shared into the chat (docs/protocols/attachments.md, "On the device")

    @Test
    fun `should refuse a shared document where the thread's record has no file, keeping the shared text`() = runTest {
        val vm = whistleViewModel(receives(AttachmentKind.IMAGE))
        val toasts = toastsOf(vm)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(
            ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment("content://docs/1", AttachmentKind.FILE), "a.pdf", 40_000)), emptyList()),
        )

        vm.onSharedIn(SharedContent(documents = listOf("content://docs/1"), text = "for you"))
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_not_accepted), toasts)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        assertEquals("for you", vm.uiState.value.messageInput)
    }

    @Test
    fun `should add nothing to a conversation that never loads, and say attachments are not available`() = runTest {
        whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(null))
        val vm = viewModel().also { advanceUntilIdle() }
        val toasts = toastsOf(vm)

        vm.onSharedIn(SharedContent(media = listOf("content://media/1"), text = "hello"))
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_not_available), toasts)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        assertEquals("", vm.uiState.value.messageInput)
        verify(classifyPickedAttachmentsUseCase, never()).invoke(any())
    }

    private suspend fun TestScope.holdPhoto(vm: ChatViewModel, uri: String) {
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(uri, AttachmentKind.IMAGE), null, null)), emptyList()))
        vm.onPhotosPicked(listOf(uri))
        advanceUntilIdle()
    }

    private suspend fun TestScope.holdDocument(vm: ChatViewModel, uri: String, name: String) {
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(uri, AttachmentKind.FILE), name, 40_000)), emptyList()))
        vm.onDocumentsPicked(listOf(uri))
        advanceUntilIdle()
    }

    private fun TestScope.toastsOf(viewModel: ChatViewModel): List<Int> {
        val toasts = mutableListOf<Int>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.transientMessages.toList(toasts)
        }
        return toasts
    }

    /** A held draft that does nothing when discarded. */
    private class FakeDraft(override val durationMs: Long = 7_000) : VoiceNoteDraft {
        override val waveform: ByteArray get() = byteArrayOf(10, 90, 40)
        override val paddedSize: Long = 4_096
        override val playbackId: String = "draft-1"
        override fun discard() = Unit
    }

    private fun receives(vararg kinds: AttachmentKind) = PeerAttachmentSupport.Supported(receive = kinds.toSet(), maxBytes = 104_857_600L)

    private fun sentMessage() = Message(
        id = "msg_1",
        conversationId = CONVERSATION_ID,
        senderId = OWN_DID,
        content = "",
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.IMAGE,
    )

    private fun whistle(): Conversation = Conversation(
        id = CONVERSATION_ID,
        name = "Nyx Demo Desk",
        participants = listOf(
            Participant(OWN_DID, "Current User", null, ParticipantRole.OWNER, 0L, isCurrentUser = true),
            Participant(THREAD_DID, "Nyx Demo Desk", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.WHISTLE,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private companion object {
        const val CONVERSATION_ID = "whistle-1"
        const val OWN_DID = "did:peer:2.Ez6LSpWhistleSelf"
        const val THREAD_DID = "did:peer:2.Ez6LSpThread"
        const val PHOTO = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012345"
        const val PHOTO_2 = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012347"
        const val STILL = "nyx-capture://still"
        const val GIF = "nyx-capture://gif"
        const val ANIMATED = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012346"
        const val DOCUMENT = "content://com.android.providers.downloads.documents/document/42"
        const val DOCUMENT_2 = "content://com.android.providers.downloads.documents/document/43"
        const val ORG_IMAGE = "org-image-1"
    }
}
