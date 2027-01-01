package com.nyx.nyxchat.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentDownloadUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CancelAttachmentSendUseCase
import com.nyx.nyxchat.domain.attachment.usecase.CapturedPhotoParams
import com.nyx.nyxchat.domain.attachment.usecase.ClassifiedPick
import com.nyx.nyxchat.domain.attachment.usecase.ClassifiedPicks
import com.nyx.nyxchat.domain.attachment.usecase.ClassifyPickedAttachmentsParams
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
import com.nyx.nyxchat.domain.attachment.usecase.KeptCameraVideo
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
import com.nyx.nyxchat.domain.devices.ChatSetup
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
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * The composer's attachments (`docs/protocols/attachments.md`, "On the device" step 1): the gating of the
 * attach control in direct chats and groups, the sheet's decisions as the picks come back, the
 * camera frame and recording, the selection strip with its caption and each photo's own "Send as
 * file", and Send handing the use case the right items, the ones going as a file marked as such.
 * Videos are offered and taken only where a peer receives them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelAttachmentsTest {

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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        runBlocking {
            whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(directConversation()))
            whenever(getChatMessagesUseCase.invoke(any(), any())).thenReturn(windowFlowOf(emptyList()))
        }
        whenever(getGroupMembersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(getGroupSendersUseCase(any())).thenReturn(flowOf(emptyList()))
        whenever(observeGroupAdminUseCase(any())).thenReturn(flowOf(GroupAdmin()))
        whenever(getGroupsWeWereRemovedFromUseCase()).thenReturn(flowOf(emptySet()))
        whenever(observeAttachmentSendFailuresUseCase()).thenReturn(flowOf(emptyMap()))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** What the chat still lacks on this device; null where it is set up. */
    private var chatSetup: ChatSetup? = null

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
        ObserveChatSetupUseCase { flowOf(chatSetup) },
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

    /** A ViewModel over a direct chat, loaded. */
    private fun TestScope.directViewModel(): ChatViewModel = viewModel().also { advanceUntilIdle() }

    // Gating

    @Test
    fun `should offer the mic and the attach control in a direct chat and a group, whatever the peers have announced`() = runTest {
        val direct = directViewModel()
        assertEquals(AttachmentSendAvailability.Available, direct.uiState.value.attachAvailability)
        assertTrue(direct.uiState.value.showsVoiceRecorder)

        whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(groupConversation()))
        val group = directViewModel()
        assertEquals(AttachmentSendAvailability.Available, group.uiState.value.attachAvailability)
        assertTrue(group.uiState.value.showsVoiceRecorder)
    }

    @Test
    fun `should hide the control in a whistle thread`() = runTest {
        whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(directConversation().copy(type = ConversationType.WHISTLE, name = "Nyx Demo Desk")))

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(AttachmentSendAvailability.Hidden, vm.uiState.value.attachAvailability)
    }

    @Test
    fun `should open the sheet when the control is tapped`() = runTest {
        // Given
        val vm = directViewModel()

        // When
        vm.onAttachClicked()

        // Then
        assertTrue(vm.uiState.value.showAttachSheet)
    }

    // The sheet's decisions

    @Test
    fun `should hold a still photo as an image and an animated one as a file, each with its name and size`() = runTest {
        // Given - the classifier, reading the picks' bytes, decided for each
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(
            ClassifiedPicks(
                listOf(
                    ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), "IMG_0001.jpg", 1_200_000),
                    ClassifiedPick(OutgoingAttachment(ANIMATED, AttachmentKind.FILE, sentAsFile = true), "dance.gif", 300_000),
                ),
                tooLarge = emptyList(),
            ),
        )

        // When
        vm.onPhotosPicked(listOf(PHOTO, ANIMATED))
        advanceUntilIdle()

        // Then
        val params = argumentCaptor<ClassifyPickedAttachmentsParams>()
        verify(classifyPickedAttachmentsUseCase).invoke(params.capture())
        assertEquals(listOf(PHOTO, ANIMATED), params.firstValue.uris)
        assertTrue(params.firstValue.fromPhotoPicker)
        assertEquals(
            listOf(
                PendingAttachment(PHOTO, AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "IMG_0001.jpg", size = 1_200_000),
                PendingAttachment(ANIMATED, AttachmentKind.FILE, AttachmentOrigin.PHOTO_PICKER, displayName = "dance.gif", size = 300_000),
            ),
            vm.uiState.value.pendingAttachments,
        )
        assertFalse(vm.uiState.value.isAddingAttachments)
    }

    @Test
    fun `should hold documents as files`() = runTest {
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), null, null)), emptyList()))

        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()

        val params = argumentCaptor<ClassifyPickedAttachmentsParams>()
        verify(classifyPickedAttachmentsUseCase).invoke(params.capture())
        assertFalse(params.firstValue.fromPhotoPicker)
        assertEquals(listOf(PendingAttachment(DOCUMENT, AttachmentKind.FILE, AttachmentOrigin.DOCUMENT)), vm.uiState.value.pendingAttachments)
    }

    @Test
    fun `should say a pick is too large and keep the rest`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), null, null)), tooLarge = listOf("$DOCUMENT/huge")))

        vm.onDocumentsPicked(listOf(DOCUMENT, "$DOCUMENT/huge"))
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_too_large), toasts)
        assertEquals(1, vm.uiState.value.pendingAttachments.size)
    }

    @Test
    fun `should hold at most ten items and say so`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenAnswer { invocation ->
            ClassifiedPicks(invocation.getArgument<ClassifyPickedAttachmentsParams>(0).uris.map { ClassifiedPick(OutgoingAttachment(it, AttachmentKind.FILE), null, null) }, emptyList())
        }

        vm.onDocumentsPicked(List(8) { "$DOCUMENT/$it" })
        advanceUntilIdle()
        vm.onDocumentsPicked(List(3) { "$DOCUMENT/more-$it" })
        advanceUntilIdle()

        assertEquals(SendAttachmentsUseCase.MAX_ITEMS, vm.uiState.value.pendingAttachments.size)
        assertEquals(listOf(R.string.attachment_error_too_many_items), toasts)
    }

    @Test
    fun `should hold each source once`() = runTest {
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), null, null)), emptyList()))

        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()
        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.pendingAttachments.size)
    }

    // The camera frame

    @Test
    fun `should keep a captured frame in memory and hold it as a camera photo`() = runTest {
        // Given
        val vm = directViewModel()
        vm.onAttachClicked()
        vm.onCameraRequested()
        assertFalse(vm.uiState.value.showAttachSheet)
        assertTrue(vm.uiState.value.showCamera)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))

        // When
        vm.onPhotoCaptured(jpeg, rotationDegrees = 90)
        advanceUntilIdle()

        // Then - the frame and its turn went to the keeper, the camera closed, the photo is held
        val params = argumentCaptor<CapturedPhotoParams>()
        verify(keepCapturedPhotoUseCase).invoke(params.capture())
        assertTrue(jpeg.contentEquals(params.firstValue.jpeg))
        assertEquals(90, params.firstValue.rotationDegrees)
        assertFalse(vm.uiState.value.showCamera)
        assertEquals(listOf(PendingAttachment(CAPTURE, AttachmentKind.IMAGE, AttachmentOrigin.CAMERA)), vm.uiState.value.pendingAttachments)
    }

    @Test
    fun `should say so when the frame cannot be kept`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(null)

        vm.onPhotoCaptured(ByteArray(3), rotationDegrees = 0)
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_capture_failed), toasts)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
    }

    @Test
    fun `should drop a kept frame when its chip is removed, and keep a pick's grant alone`() = runTest {
        // Given - a camera photo and a document held
        val vm = directViewModel()
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), null, null)), emptyList()))
        vm.onPhotoCaptured(ByteArray(3), 0)
        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()
        val (camera, document) = vm.uiState.value.pendingAttachments

        // When
        vm.onRemoveAttachment(document)
        vm.onRemoveAttachment(camera)

        // Then - the frame leaves memory; a pick had no grant taken yet, so nothing to give back
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
        verify(discardCapturedPhotoUseCase, never()).invoke(DOCUMENT)
    }

    @Test
    fun `should put an edited photo where its original was, and open no editor on a file`() = runTest {
        // Given - a camera photo and a document held
        val vm = directViewModel()
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), null, null)), emptyList()))
        vm.onPhotoCaptured(ByteArray(3), 0)
        vm.onDocumentsPicked(listOf(DOCUMENT))
        advanceUntilIdle()
        val (photo, document) = vm.uiState.value.pendingAttachments

        // When - the editor opens on the file, then on the photo, which it replaces
        vm.onEditPhoto(document)
        assertNull(vm.uiState.value.editingPhoto)
        vm.onEditPhoto(photo)
        assertEquals(CAPTURE, vm.uiState.value.editingPhoto)
        vm.onPhotoEdited(CAPTURE, EDITED)

        // Then - the edit stands in the photo's place, the file stays after it, the editor is closed
        assertEquals(
            listOf(PendingAttachment(EDITED, AttachmentKind.IMAGE, AttachmentOrigin.CAMERA), document),
            vm.uiState.value.pendingAttachments,
        )
        assertNull(vm.uiState.value.editingPhoto)
        // the original frame is given back once the edit stands in its place, the edit is kept
        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
        verify(discardCapturedPhotoUseCase, never()).invoke(EDITED)
    }

    @Test
    fun `should drop an edit whose original left the selection`() = runTest {
        val vm = directViewModel()
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        vm.onPhotoCaptured(ByteArray(3), 0)
        advanceUntilIdle()
        vm.onEditPhoto(vm.uiState.value.pendingAttachments.single())
        vm.onRemoveAttachment(vm.uiState.value.pendingAttachments.single())

        vm.onPhotoEdited(CAPTURE, EDITED)

        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        assertNull(vm.uiState.value.editingPhoto)
        verify(discardCapturedPhotoUseCase).invoke(EDITED)
    }

    @Test
    fun `should drop a kept frame that would pass the item limit`() = runTest {
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenAnswer { invocation ->
            ClassifiedPicks(invocation.getArgument<ClassifyPickedAttachmentsParams>(0).uris.map { ClassifiedPick(OutgoingAttachment(it, AttachmentKind.FILE), null, null) }, emptyList())
        }
        vm.onDocumentsPicked(List(SendAttachmentsUseCase.MAX_ITEMS) { "$DOCUMENT/$it" })
        advanceUntilIdle()
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))

        vm.onPhotoCaptured(ByteArray(3), 0)
        advanceUntilIdle()

        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
        assertEquals(SendAttachmentsUseCase.MAX_ITEMS, vm.uiState.value.pendingAttachments.size)
    }

    // Videos

    @Test
    fun `should offer videos in a direct chat`() = runTest {
        assertTrue(directViewModel().uiState.value.offersVideo)
    }

    @Test
    fun `should hold a picked video as a video, with its name and size`() = runTest {
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(
            ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(VIDEO, AttachmentKind.VIDEO), "PXL_1.mp4", 61_700_000)), emptyList()),
        )

        vm.onPhotosPicked(listOf(VIDEO))
        advanceUntilIdle()

        assertEquals(
            listOf(PendingAttachment(VIDEO, AttachmentKind.VIDEO, AttachmentOrigin.PHOTO_PICKER, displayName = "PXL_1.mp4", size = 61_700_000)),
            vm.uiState.value.pendingAttachments,
        )
    }

    @Test
    fun `should say a picked video is too long and keep the rest`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(
            ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), null, null)), emptyList(), tooLong = listOf(VIDEO)),
        )

        vm.onPhotosPicked(listOf(VIDEO, PHOTO))
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_too_long), toasts)
        assertEquals(listOf(PHOTO), vm.uiState.value.pendingAttachments.map { it.sourceUri })
    }

    // Shared into the chat

    @Test
    fun `should put shared text in the draft and shared media and files through the pick pipeline, sending nothing`() = runTest {
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenAnswer { call ->
            val params = call.getArgument<ClassifyPickedAttachmentsParams>(0)
            ClassifiedPicks(
                params.uris.map { uri ->
                    ClassifiedPick(OutgoingAttachment(uri, if (params.fromPhotoPicker) AttachmentKind.IMAGE else AttachmentKind.FILE), null, null)
                },
                emptyList(),
            )
        }

        vm.onSharedIn(SharedContent(media = listOf(PHOTO), documents = listOf("content://docs/1"), text = "look at this"))
        advanceUntilIdle()

        val params = argumentCaptor<ClassifyPickedAttachmentsParams>()
        verify(classifyPickedAttachmentsUseCase, times(2)).invoke(params.capture())
        assertEquals(listOf(ClassifyPickedAttachmentsParams(listOf(PHOTO), true), ClassifyPickedAttachmentsParams(listOf("content://docs/1"), false)), params.allValues)
        assertEquals(listOf(PHOTO, "content://docs/1"), vm.uiState.value.pendingAttachments.map { it.sourceUri })
        assertEquals("look at this", vm.uiState.value.messageInput)
        verifyNoInteractions(sendAttachmentsUseCase)
        verifyNoInteractions(sendMessageUseCase)
    }

    @Test
    fun `should add shared text after what the user already typed`() = runTest {
        val vm = directViewModel()
        vm.updateMessageInput("see")

        vm.onSharedIn(SharedContent(text = "https://example.com"))
        advanceUntilIdle()

        assertEquals("see\nhttps://example.com", vm.uiState.value.messageInput)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
    }

    @Test
    fun `should take nothing shared into a chat this device cannot write in yet, and hand the share back`() = runTest {
        chatSetup = ChatSetup.NOT_SET_UP
        val vm = directViewModel()
        vm.updateMessageInput("see")
        var handedBack = 0

        vm.onShareClaimed(SharedContent(media = listOf(PHOTO), text = "https://example.com")) { handedBack++ }
        advanceUntilIdle()

        assertEquals("see", vm.uiState.value.messageInput)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        assertEquals(1, handedBack)
        verifyNoInteractions(classifyPickedAttachmentsUseCase)
    }

    @Test
    fun `should hand the camera a fresh recording target, or none when it cannot be made`() = runTest {
        val vm = directViewModel()
        val target = CameraVideoTarget(RECORDING, "/data/no_backup/tmp/1.mp4")
        whenever(startCameraVideoUseCase.invoke()).thenReturn(target)
        assertEquals(target, vm.newCameraVideo())

        whenever(startCameraVideoUseCase.invoke()).thenAnswer { throw java.io.IOException("disk full") }
        assertNull(vm.newCameraVideo())
    }

    @Test
    fun `should hold a finished recording as a camera video and close the camera`() = runTest {
        // Given
        val vm = directViewModel()
        vm.onCameraRequested()
        whenever(keepCameraVideoUseCase.invoke(RECORDING)).thenReturn(KeptCameraVideo(OutgoingAttachment(RECORDING, AttachmentKind.VIDEO), 9_000))

        // When
        vm.onCameraVideoRecorded(RECORDING)
        advanceUntilIdle()

        // Then
        assertFalse(vm.uiState.value.showCamera)
        assertEquals(listOf(PendingAttachment(RECORDING, AttachmentKind.VIDEO, AttachmentOrigin.CAMERA, size = 9_000)), vm.uiState.value.pendingAttachments)
        verifyNoInteractions(discardCameraVideoUseCase)
    }

    @Test
    fun `should say so when a recording is gone or empty`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        whenever(keepCameraVideoUseCase.invoke(RECORDING)).thenReturn(null)

        vm.onCameraVideoRecorded(RECORDING)
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_error_record_failed), toasts)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
    }

    @Test
    fun `should delete a recording that would pass the item limit or that no peer takes any more`() = runTest {
        // Given - ten items held
        val vm = directViewModel()
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenAnswer { invocation ->
            ClassifiedPicks(invocation.getArgument<ClassifyPickedAttachmentsParams>(0).uris.map { ClassifiedPick(OutgoingAttachment(it, AttachmentKind.FILE), null, null) }, emptyList())
        }
        vm.onDocumentsPicked(List(SendAttachmentsUseCase.MAX_ITEMS) { "$DOCUMENT/$it" })
        advanceUntilIdle()
        whenever(keepCameraVideoUseCase.invoke(any())).thenAnswer { KeptCameraVideo(OutgoingAttachment(it.getArgument(0), AttachmentKind.VIDEO), 10) }

        // When
        vm.onCameraVideoRecorded(RECORDING)
        advanceUntilIdle()

        // Then
        verify(discardCameraVideoUseCase).invoke(RECORDING)
        assertEquals(SendAttachmentsUseCase.MAX_ITEMS, vm.uiState.value.pendingAttachments.size)
    }

    @Test
    fun `should delete a recording when its chip is removed, the camera drops it or the screen goes`() = runTest {
        // Given - a camera video and a camera photo held
        val vm = directViewModel()
        whenever(keepCameraVideoUseCase.invoke(RECORDING)).thenReturn(KeptCameraVideo(OutgoingAttachment(RECORDING, AttachmentKind.VIDEO), 9_000))
        whenever(keepCameraVideoUseCase.invoke("$RECORDING-2")).thenReturn(KeptCameraVideo(OutgoingAttachment("$RECORDING-2", AttachmentKind.VIDEO), 9_000))
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        vm.onCameraVideoRecorded(RECORDING)
        vm.onPhotoCaptured(ByteArray(3), 0)
        vm.onCameraVideoRecorded("$RECORDING-2")
        advanceUntilIdle()

        // When - the first chip removed: the recording's file goes, by the video use case only
        vm.onRemoveAttachment(vm.uiState.value.pendingAttachments.first())
        verify(discardCameraVideoUseCase).invoke(RECORDING)
        verify(discardCapturedPhotoUseCase, never()).invoke(RECORDING)

        // ...the camera drops a failed one
        vm.onCameraVideoDiscarded("$RECORDING-3")
        verify(discardCameraVideoUseCase).invoke("$RECORDING-3")

        // ...and the screen goes: each held capture by its own kind
        ViewModelStore().apply { put("chat", vm) }.clear()
        verify(discardCameraVideoUseCase).invoke("$RECORDING-2")
        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
        verify(discardCameraVideoUseCase, never()).invoke(CAPTURE)
    }

    @Test
    fun `should send a held video as a video`() = runTest {
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(VIDEO, AttachmentKind.VIDEO), fromPhotoPicker = true)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())

        vm.sendMessage()
        advanceUntilIdle()

        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertEquals(listOf(OutgoingAttachment(VIDEO, AttachmentKind.VIDEO)), params.firstValue.items)
    }

    @Test
    fun `should clear a pending reply when attachments are sent, sending no quote with them`() = runTest {
        // Given - a reply picked on a message of this chat, and a held file
        val original = sentMessage().copy(id = "orig", wireId = "orig", content = "lunch?", type = MessageType.TEXT)
        whenever(getChatMessagesUseCase.invoke(any(), any())).thenReturn(windowFlowOf(listOf(original)))
        val vm = directViewModel()
        vm.startReply("orig")
        assertEquals("orig", vm.uiState.value.replyingTo?.id)
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then
        verify(sendAttachmentsUseCase).invoke(any())
        assertNull(vm.uiState.value.replyingTo)
    }

    // View once

    @Test
    fun `should offer view once for one photo or video with no text, and send it as view once`() = runTest {
        // Given - one photo held
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
        assertTrue(vm.uiState.value.viewOnceOffered)

        // When
        vm.onViewOnceChanged(true)
        assertTrue(vm.uiState.value.viewOnce)
        vm.sendMessage()
        advanceUntilIdle()

        // Then - sent view-once, and the switch is off again for the next pick
        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertTrue(params.firstValue.viewOnce)
        assertFalse(vm.uiState.value.viewOnce)
    }

    @Test
    fun `should not offer view once for a file, two items, a caption or a photo sent as a file`() = runTest {
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        assertFalse(vm.uiState.value.viewOnceOffered)

        val photo = directViewModel()
        holdOne(photo, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        assertTrue(photo.uiState.value.viewOnceOffered)
        photo.updateMessageInput("look")
        assertFalse(photo.uiState.value.viewOnceOffered)
        photo.updateMessageInput("")
        holdOne(photo, OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE), fromPhotoPicker = true)
        assertFalse(photo.uiState.value.viewOnceOffered)
    }

    @Test
    fun `should hold the send while a caption or a second item stands in the way of view once`() = runTest {
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
        vm.onViewOnceChanged(true)
        assertFalse(vm.uiState.value.offersSendAsFile)

        // A share can still bring a text, and a slow pick a second photo
        vm.updateMessageInput("a caption")
        vm.sendMessage()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.canSendDraft)
        assertTrue(vm.uiState.value.showsViewOnce)

        vm.updateMessageInput("")
        holdOne(vm, OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE), fromPhotoPicker = true)
        vm.sendMessage()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.canSendDraft)
        verify(sendAttachmentsUseCase, never()).invoke(any())

        vm.onRemoveAttachment(vm.uiState.value.pendingAttachments.last())
        assertTrue(vm.uiState.value.viewOnce)
        vm.sendMessage()
        advanceUntilIdle()

        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertTrue(params.firstValue.viewOnce)
    }

    @Test
    fun `should bring the view once switch back with the selection when the send is refused`() = runTest {
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        whenever(sendAttachmentsUseCase.invoke(any())).thenThrow(IllegalStateException("not stored"))
        vm.onViewOnceChanged(true)

        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.pendingAttachments.size)
        assertTrue(vm.uiState.value.viewOnce)
    }

    // Send

    @Test
    fun `should send the held items with the caption and clear both`() = runTest {
        // Given - a photo, a camera photo and a file, and a caption
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        vm.onPhotoCaptured(ByteArray(3), 0)
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        vm.updateMessageInput("  The second page  ")
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
        assertTrue(vm.uiState.value.canSendDraft)

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - the use case gets the items in order with their kinds, the caption trimmed; the text path is not used
        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertEquals(CONVERSATION_ID, params.firstValue.conversationId)
        assertEquals(OWN_DID, params.firstValue.senderId)
        assertEquals("The second page", params.firstValue.caption)
        assertEquals(
            listOf(
                OutgoingAttachment(PHOTO, AttachmentKind.IMAGE),
                OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE),
                OutgoingAttachment(DOCUMENT, AttachmentKind.FILE),
            ),
            params.firstValue.items,
        )
        assertNull(params.firstValue.voiceNote)
        verifyNoInteractions(sendMessageUseCase)
        assertEquals("", vm.uiState.value.messageInput)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        // The frame is the message's now: nothing drops it
        verifyNoInteractions(discardCapturedPhotoUseCase)
    }

    @Test
    fun `should send items with no caption as null`() = runTest {
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())
        assertTrue("Send is offered for items alone", vm.uiState.value.canSendDraft)

        vm.sendMessage()
        advanceUntilIdle()

        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertNull(params.firstValue.caption)
    }

    @Test
    fun `should send only the photo whose send-as-file is on as a file, marked as such`() = runTest {
        // Given - two photos and a document; "send as file" on the first photo alone
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        holdOne(vm, OutgoingAttachment(PHOTO_2, AttachmentKind.IMAGE), fromPhotoPicker = true)
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        val (first, second, document) = vm.uiState.value.pendingAttachments
        vm.onSendAsFileChanged(first, true)
        assertEquals(listOf(true, false, false), vm.uiState.value.pendingAttachments.map { it.sendAsFile })
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - that photo is a file carrying the flag; the other photo is re-encoded; the document is a plain file
        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertEquals(
            listOf(
                OutgoingAttachment(first.sourceUri, AttachmentKind.FILE, sentAsFile = true),
                OutgoingAttachment(second.sourceUri, AttachmentKind.IMAGE),
                OutgoingAttachment(document.sourceUri, AttachmentKind.FILE),
            ),
            params.firstValue.items,
        )
    }

    @Test
    fun `should send an animated picture as a file marked sent as a file`() = runTest {
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(ANIMATED, AttachmentKind.FILE, sentAsFile = true), fromPhotoPicker = true)
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())

        vm.sendMessage()
        advanceUntilIdle()

        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertEquals(
            listOf(OutgoingAttachment(ANIMATED, AttachmentKind.FILE, sentAsFile = true), OutgoingAttachment(DOCUMENT, AttachmentKind.FILE)),
            params.firstValue.items,
        )
    }

    @Test
    fun `should drop a photo's send-as-file with the photo, so the next photo goes as a photo`() = runTest {
        // Given - "send as file" on a photo, which is then removed, and another photo picked
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        vm.onSendAsFileChanged(vm.uiState.value.pendingAttachments.single(), true)
        vm.onRemoveAttachment(vm.uiState.value.pendingAttachments.single())
        holdOne(vm, OutgoingAttachment(PHOTO_2, AttachmentKind.IMAGE), fromPhotoPicker = true)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then
        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertEquals(listOf(OutgoingAttachment(PHOTO_2, AttachmentKind.IMAGE)), params.firstValue.items)
    }

    @Test
    fun `should offer no send-as-file for a camera photo or a file`() = runTest {
        // Given - a camera photo and a document held
        val vm = directViewModel()
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        vm.onPhotoCaptured(ByteArray(3), 0)
        advanceUntilIdle()
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        val (camera, document) = vm.uiState.value.pendingAttachments
        assertFalse(camera.offersSendAsFile)
        assertFalse(document.offersSendAsFile)
        whenever(sendAttachmentsUseCase.invoke(any())).thenReturn(sentMessage())

        // When - the choice is asked of them anyway
        vm.onSendAsFileChanged(camera, true)
        vm.onSendAsFileChanged(document, true)
        assertEquals(listOf(false, false), vm.uiState.value.pendingAttachments.map { it.sendAsFile })
        vm.sendMessage()
        advanceUntilIdle()

        // Then - neither took it: the frame is re-encoded as a photo, the document is a plain file
        val params = argumentCaptor<SendAttachmentsParams>()
        verify(sendAttachmentsUseCase).invoke(params.capture())
        assertEquals(
            listOf(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE), OutgoingAttachment(DOCUMENT, AttachmentKind.FILE)),
            params.firstValue.items,
        )
    }

    @Test
    fun `should bring each photo's send-as-file back with the selection when the use case refuses`() = runTest {
        val vm = directViewModel()
        holdOne(vm, OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), fromPhotoPicker = true)
        vm.onSendAsFileChanged(vm.uiState.value.pendingAttachments.single(), true)
        whenever(sendAttachmentsUseCase.invoke(any())).thenAnswer { throw AppError.ValidationError("refused", field = SendAttachmentsUseCase.FIELD_ITEMS) }

        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(listOf(true), vm.uiState.value.pendingAttachments.map { it.sendAsFile })
    }

    @Test
    fun `should keep the draft and say the caption is too long rather than send it`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        vm.updateMessageInput("x".repeat(1_001))

        vm.sendMessage()
        advanceUntilIdle()

        verifyNoInteractions(sendAttachmentsUseCase)
        assertEquals(listOf(R.string.error_message_too_long), toasts)
        assertEquals("x".repeat(1_001), vm.uiState.value.messageInput)
        assertEquals(1, vm.uiState.value.pendingAttachments.size)
    }

    @Test
    fun `should bring the selection back and say why when the use case refuses`() = runTest {
        // Given - the conversation closed between the pick and the send
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        vm.updateMessageInput("a caption")
        whenever(sendAttachmentsUseCase.invoke(any())).thenAnswer {
            throw AppError.ValidationError("This conversation takes no attachments from this build", field = SendAttachmentsUseCase.FIELD_CONVERSATION)
        }

        // When
        vm.sendMessage()
        advanceUntilIdle()

        // Then - nothing was stored, so nothing is lost
        assertEquals(listOf(R.string.attachment_error_not_available), toasts)
        assertEquals(listOf(PendingAttachment(DOCUMENT, AttachmentKind.FILE, AttachmentOrigin.DOCUMENT)), vm.uiState.value.pendingAttachments)
        assertEquals("a caption", vm.uiState.value.messageInput)
    }

    @Test
    fun `should map the use case's other refusals to their texts`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)
        holdOne(vm, OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), fromPhotoPicker = false)
        val refusals = listOf(
            SendAttachmentsUseCase.FIELD_ITEMS to R.string.attachment_error_too_many_items,
            SendAttachmentsUseCase.FIELD_CAPTION to R.string.error_message_too_long,
            null to R.string.attachment_error_not_sent,
        )

        for ((field, _) in refusals) {
            whenever(sendAttachmentsUseCase.invoke(any())).thenAnswer { throw AppError.ValidationError("refused", field = field) }
            vm.sendMessage()
            advanceUntilIdle()
        }

        assertEquals(refusals.map { it.second }, toasts)
    }

    @Test
    fun `should still send a plain text when nothing is held`() = runTest {
        val vm = directViewModel()
        vm.updateMessageInput("hello")
        whenever(sendMessageUseCase.invoke(any())).thenReturn(sentMessage())

        vm.sendMessage()
        advanceUntilIdle()

        verify(sendMessageUseCase).invoke(any())
        verifyNoInteractions(sendAttachmentsUseCase)
    }

    @Test
    fun `should drop the held camera frames when the screen goes`() = runTest {
        val vm = directViewModel()
        whenever(keepCapturedPhotoUseCase.invoke(any())).thenReturn(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE))
        vm.onPhotoCaptured(ByteArray(3), 0)
        advanceUntilIdle()

        // When - the store that owns it clears, as the back stack entry's does when the chat is left
        ViewModelStore().apply { put("chat", vm) }.clear()

        // Then
        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
    }

    // Pasted and keyboard-inserted images

    private val pasted = ReceivedImage(byteArrayOf(1, 2, 3), "image/png")

    @Test
    fun `should hold a received image staged in memory as a pick, and drop it from memory when removed`() = runTest {
        val vm = directViewModel()
        whenever(keepCapturedPhotoUseCase.stage(any(), anyOrNull())).thenReturn(CAPTURE)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(OutgoingAttachment(CAPTURE, AttachmentKind.IMAGE), null, 3)), emptyList()))

        vm.onImagesReceived { listOf(pasted) }
        advanceUntilIdle()

        val params = argumentCaptor<ClassifyPickedAttachmentsParams>()
        verify(classifyPickedAttachmentsUseCase).invoke(params.capture())
        assertEquals(listOf(CAPTURE), params.firstValue.uris)
        assertTrue(params.firstValue.fromPhotoPicker)
        val held = vm.uiState.value.pendingAttachments.single()
        assertEquals(PendingAttachment(CAPTURE, AttachmentKind.IMAGE, AttachmentOrigin.PASTED, size = 3), held)

        vm.onRemoveAttachment(held)

        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
    }

    @Test
    fun `should drop a received image from memory when it does not enter the selection`() = runTest {
        val vm = directViewModel()
        whenever(keepCapturedPhotoUseCase.stage(any(), anyOrNull())).thenReturn(CAPTURE)
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(emptyList(), tooLarge = listOf(CAPTURE)))

        vm.onImagesReceived { listOf(pasted) }
        advanceUntilIdle()

        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        verify(discardCapturedPhotoUseCase).invoke(CAPTURE)
    }

    @Test
    fun `should take no received image while the attach control is hidden`() = runTest {
        whenever(getConversationByIdUseCase.invoke(any())).thenReturn(flowOf(directConversation().copy(type = ConversationType.WHISTLE, name = "Nyx Demo Desk")))
        val vm = directViewModel()

        var read = false
        vm.onImagesReceived {
            read = true
            listOf(pasted)
        }
        advanceUntilIdle()

        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        verify(keepCapturedPhotoUseCase, never()).stage(any(), anyOrNull())
        assertFalse(read)
    }

    @Test
    fun `should show adding while a received image is read, and drop an unreadable one`() = runTest {
        val vm = directViewModel()
        val toasts = toastsOf(vm)

        var addingDuringRead = false
        vm.onImagesReceived {
            addingDuringRead = vm.uiState.value.isAddingAttachments
            listOf(null)
        }
        advanceUntilIdle()

        assertTrue(addingDuringRead)

        assertFalse(vm.uiState.value.isAddingAttachments)
        assertTrue(vm.uiState.value.pendingAttachments.isEmpty())
        verify(keepCapturedPhotoUseCase, never()).stage(any(), anyOrNull())
        assertEquals(listOf(R.string.attachment_error_prepare), toasts)
    }

    /** Holds [item] through the classifier, as a pick of the kind the sheet decided, unnamed and unsized. */
    private suspend fun TestScope.holdOne(vm: ChatViewModel, item: OutgoingAttachment, fromPhotoPicker: Boolean) {
        whenever(classifyPickedAttachmentsUseCase.invoke(any())).thenReturn(ClassifiedPicks(listOf(ClassifiedPick(item, null, null)), emptyList()))
        if (fromPhotoPicker) vm.onPhotosPicked(listOf(item.sourceUri)) else vm.onDocumentsPicked(listOf(item.sourceUri))
        advanceUntilIdle()
    }

    /** Collects every one-shot message [viewModel] raises from now on, as the screen would toast them. */
    private fun TestScope.toastsOf(viewModel: ChatViewModel): List<Int> {
        val toasts = mutableListOf<Int>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.transientMessages.toList(toasts)
        }
        return toasts
    }

    private fun sentMessage() = Message(
        id = "msg_1",
        conversationId = CONVERSATION_ID,
        senderId = OWN_DID,
        content = "",
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.FILE,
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

    private fun groupConversation(): Conversation = directConversation().copy(
        name = "Release crew",
        type = ConversationType.GROUP,
        participants = listOf(
            Participant(OWN_GROUP_DID, "Current User", null, ParticipantRole.OWNER, 0L, isCurrentUser = true),
            Participant(MARK_GROUP_DID, "Mark", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
    )

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val OWN_DID = "did:peer:2.Ez6LSpSelf"
        const val PEER_DID = "did:peer:2.Ez6LSpAlice"
        const val OWN_GROUP_DID = "did:peer:2.Ez6LSpSelfInGroup"
        const val MARK_GROUP_DID = "did:peer:2.Ez6LSpMarkInGroup"
        const val PHOTO = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012345"
        const val PHOTO_2 = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012347"
        const val ANIMATED = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012346"
        const val DOCUMENT = "content://com.android.providers.downloads.documents/document/42"
        const val CAPTURE = "nyx-capture://0f8fad5b-d9cb-469f-a165-70867728950e"
        const val EDITED = "nyx-capture://5a7a4c0e-2b0f-4a58-8d6e-3b1b6f0c9a11"
        const val VIDEO = "content://media/picker/0/com.android.providers.media.photopicker/media/1000054321"
        const val RECORDING = "file:///data/user/0/com.nyx.nyxchat/no_backup/tmp/7c9e6679-7425-40de-944b-e07fc1f90ae7.mp4"
    }
}
