package com.nyx.nyxchat.ui.attachmentviewer

import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.usecase.CloseAttachmentPlayerUseCase
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentParams
import com.nyx.nyxchat.domain.attachment.usecase.DownloadAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerParams
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerUseCase
import com.nyx.nyxchat.domain.chat.usecase.DeleteMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.DeleteForMeResult
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.ExportHandoverContracts
import com.nyx.nyxchat.ui.chat.ExportLaunch
import com.nyx.nyxchat.ui.chat.ExportSaveRequest
import com.nyx.nyxchat.ui.chat.Media3VoicePlayback
import com.nyx.nyxchat.ui.chat.components.isTerminal
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * The viewer's ViewModel (`docs/protocols/attachments.md`, "On the device"): it finds its item in the conversation and
 * follows it, opens a video's player as soon as the video can be opened, once, leaves an image to
 * Coil, downloads on request, and closes the player when it goes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentViewerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val getChatMessagesUseCase: GetChatMessagesUseCase = mock()
    private val getConversationByIdUseCase: GetConversationByIdUseCase = mock()
    private val downloadAttachmentUseCase: DownloadAttachmentUseCase = mock()
    private val exportAttachmentUseCase: ExportAttachmentUseCase = mock()
    private val exportHandoverContracts = ExportHandoverContracts(handover = mock())
    private val openAttachmentPlayerUseCase: OpenAttachmentPlayerUseCase = mock()
    private val closeAttachmentPlayerUseCase: CloseAttachmentPlayerUseCase = mock()
    private val openViewOnceUseCase: com.nyx.nyxchat.domain.message.usecase.OpenViewOnceUseCase = mock()
    private val consumeViewOnceUseCase: com.nyx.nyxchat.domain.message.usecase.ConsumeViewOnceUseCase = mock()
    private val navigationHandler: NavigationHandler = mock()
    private val deleteMessagesUseCase: DeleteMessagesUseCase = mock()
    private val chatRequests = ViewerChatRequests()
    private val viewOnceCapture = ViewOnceCapture()
    private val errorHandler: ErrorHandler = mock()

    private val player: Player = mock<Player>().also { whenever(it.playbackState).thenReturn(Player.STATE_BUFFERING) }

    @Test
    fun `should show the image it was opened on without opening a player`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(ATTACHMENT, state.item?.id)
        assertEquals(AttachmentKind.IMAGE, state.item?.kind)
        assertTrue(AttachmentAction.OPEN in state.item!!.actions)
        assertNull(state.player)
        verify(openAttachmentPlayerUseCase, never()).invoke(any())
    }

    @Test
    fun `should open and play a video as soon as it can be opened`() = runTest {
        whenever(openAttachmentPlayerUseCase(OpenAttachmentPlayerParams(ATTACHMENT, AttachmentKind.VIDEO))).thenReturn(player)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.DOWNLOADING, mediaType = "video/mp4", transferred = 400))))
        val viewModel = viewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertSame(player, state.player)
        verify(player).prepare()
        verify(player).play()
        assertEquals(ATTACHMENT, state.playback?.attachmentId)
    }

    @Test
    fun `should keep the one player while the video's download finishes under it`() = runTest {
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        val messages = MutableStateFlow(listOf(message(attachment(AttachmentKind.VIDEO, TransferState.DOWNLOADING, mediaType = "video/mp4", transferred = 400))))
        givenConversation(messages = messages)
        val viewModel = viewModel()
        advanceUntilIdle()

        messages.value = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = "video/mp4")))
        advanceUntilIdle()

        verify(openAttachmentPlayerUseCase).invoke(any())
        assertEquals(TransferState.AVAILABLE, viewModel.uiState.value.item?.state)
        assertSame(player, viewModel.uiState.value.player)
    }

    @Test
    fun `should wait with a remote video and open it once the download starts`() = runTest {
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        val messages = MutableStateFlow(listOf(message(attachment(AttachmentKind.VIDEO, TransferState.REMOTE, mediaType = "video/mp4"))))
        givenConversation(messages = messages)
        val viewModel = viewModel()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.player)
        assertTrue(AttachmentAction.DOWNLOAD in viewModel.uiState.value.item!!.actions)

        messages.value = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.DOWNLOADING, mediaType = "video/mp4", transferred = 10)))
        advanceUntilIdle()

        assertSame(player, viewModel.uiState.value.player)
    }

    @Test
    fun `should open no second player on the download's next progress after the player failed, and leave the start to a tap`() = runTest {
        // Given - a video playing progressively while it downloads
        val second: Player = mock<Player>().also { whenever(it.playbackState).thenReturn(Player.STATE_BUFFERING) }
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player, second)
        val messages = MutableStateFlow(listOf(message(attachment(AttachmentKind.VIDEO, TransferState.DOWNLOADING, mediaType = "video/mp4", transferred = 400))))
        givenConversation(messages = messages)
        val viewModel = viewModel()
        advanceUntilIdle()
        assertSame(player, viewModel.uiState.value.player)

        // When - the player fails (a stall, a codec the device lacks), then more bytes land
        listenerOf(player).onPlayerError(PlaybackException("stalled", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertNull("the failed player leaves the state with the control", viewModel.uiState.value.player)
        messages.value = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.DOWNLOADING, mediaType = "video/mp4", transferred = 800)))
        advanceUntilIdle()

        // Then - closed once, and nothing reopened behind the user's back
        verify(closeAttachmentPlayerUseCase).invoke(player)
        verify(openAttachmentPlayerUseCase, times(1)).invoke(any())
        assertNull(viewModel.uiState.value.player)
        assertNull(viewModel.uiState.value.playback)

        // When - the user taps play
        viewModel.onTogglePlayback()

        // Then - a fresh player, from the tap
        assertSame(second, viewModel.uiState.value.player)
        verify(second).prepare()
        verify(second).play()
    }

    @Test
    fun `should hand a remote item to the download job on request`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.REMOTE))))
        whenever(downloadAttachmentUseCase(any())).thenReturn(true)
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onDownload()
        advanceUntilIdle()

        verify(downloadAttachmentUseCase).invoke(DownloadAttachmentParams(ATTACHMENT))
    }

    @Test
    fun `should download nothing for an item that is already here`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onDownload()
        advanceUntilIdle()

        verify(downloadAttachmentUseCase, never()).invoke(any())
    }

    @Test
    fun `should toggle the video's playback from the control`() = runTest {
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = "video/mp4"))))
        val viewModel = viewModel()
        advanceUntilIdle()
        whenever(player.playbackState).thenReturn(Player.STATE_READY)
        whenever(player.isPlaying).thenReturn(true)

        viewModel.onTogglePlayback()

        verify(player).pause()
    }

    @Test
    fun `should empty the screen and close the player when the message is deleted under it`() = runTest {
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        val messages = MutableStateFlow(listOf(message(attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = "video/mp4"))))
        givenConversation(messages = messages)
        val viewModel = viewModel()
        advanceUntilIdle()

        messages.value = emptyList()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.isMissing)
        assertNull(state.playback)
        verify(closeAttachmentPlayerUseCase).invoke(player)
    }

    @Test
    fun `should report a missing item once the conversation has answered`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "another"))))
        val viewModel = viewModel()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isMissing)
    }

    @Test
    fun `should map our own item as ours`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.UPLOADED), senderId = OWN_DID)))
        val viewModel = viewModel()
        advanceUntilIdle()

        val item = viewModel.uiState.value.item!!
        assertTrue(item.isOwn)
        assertTrue(AttachmentAction.OPEN in item.actions)
    }

    @Test
    fun `should load nothing without its ids`() = runTest {
        val viewModel = viewModel(conversationId = "", attachmentId = "")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isMissing)
        verify(getChatMessagesUseCase, never()).holdingAttachment(any(), any())
    }

    @Test
    fun `should close the player when it is cleared`() = runTest {
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = "video/mp4"))))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onCleared()

        verify(closeAttachmentPlayerUseCase).invoke(player)
    }

    // Export (docs/protocols/attachments.md, "On the device")

    @Test
    fun `should save the item on screen through the document picker from the menu`() = runTest {
        whenever(exportAttachmentUseCase(ExportAttachmentRequest.Options(ATTACHMENT)))
            .thenReturn(ExportAttachmentResult.Offered(ExportOptions(setOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE, SaveDocument("photo.jpg", "image/jpeg"))))
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()
        val item = viewModel.uiState.value.item!!
        assertTrue(AttachmentAction.EXPORT in item.actions)

        viewModel.onSave()
        advanceUntilIdle()

        assertEquals(ExportLaunch.Save(ExportSaveRequest(item.id, "image/jpeg", "photo.jpg")), viewModel.attachmentExport.state.value.launch)
    }

    @Test
    fun `should copy the item on screen for the share sheet`() = runTest {
        whenever(exportAttachmentUseCase(ExportAttachmentRequest.Options(ATTACHMENT)))
            .thenReturn(ExportAttachmentResult.Offered(ExportOptions(setOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE, SaveDocument("photo.jpg", "image/jpeg"))))
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        viewModel.attachmentExport.onScreenActive(true)
        advanceUntilIdle()

        viewModel.onShare()
        advanceUntilIdle()

        verify(exportAttachmentUseCase).invoke(ExportAttachmentRequest.HandOver(ATTACHMENT, ExportAction.SHARE))
    }

    @Test
    fun `should offer no export in a whistle thread, and ask for none`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))), type = ConversationType.WHISTLE)
        val viewModel = viewModel()
        advanceUntilIdle()

        assertFalse(AttachmentAction.EXPORT in viewModel.uiState.value.item!!.actions)
        viewModel.onShare()
        advanceUntilIdle()

        verifyNoInteractions(exportAttachmentUseCase)
        assertNull(viewModel.attachmentExport.state.value.menu)
    }

    @Test
    fun `should offer the reaction bar only in a direct chat or group, not in a whistle thread or the note to self`() = runTest {
        val offered = ConversationType.entries.associateWith { type ->
            givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))), type = type)
            val viewModel = viewModel()
            advanceUntilIdle()
            viewModel.uiState.value.message!!.canReact
        }

        assertEquals(
            mapOf(
                ConversationType.DIRECT to true,
                ConversationType.GROUP to true,
                ConversationType.WHISTLE to false,
                ConversationType.NOTE_TO_SELF to false,
            ),
            offered,
        )
    }

    @Test
    fun `should offer nothing that tells the other side in a chat this device cannot write in yet`() = runTest {
        val offered = listOf(null, ChatSetup.NOT_SET_UP).map { setup ->
            chatSetup = setup
            givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.UPLOADED), senderId = OWN_DID)))
            val viewModel = viewModel()
            advanceUntilIdle()
            viewModel.uiState.value.message!!.run { listOf(canReply, canReact, canDeleteForEveryone, canDelete, canForward) }
        }

        assertEquals(listOf(listOf(true, true, true, true, true), listOf(false, false, false, true, true)), offered)
    }

    @Test
    fun `should offer no export for an item that is not here`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.DOWNLOADING, mediaType = "video/mp4"))))

        assertFalse(AttachmentAction.EXPORT in viewModel().also { advanceUntilIdle() }.uiState.value.item!!.actions)
    }

    @Test
    fun `should offer the export menu for an item we sent, so it can be saved or opened again`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.UPLOADED, mediaType = "video/mp4"), senderId = OWN_DID)))

        assertTrue(AttachmentAction.EXPORT in viewModel().also { advanceUntilIdle() }.uiState.value.item!!.actions)
    }

    @Test
    fun `should offer no export for an item we sent that failed`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.FAILED), senderId = OWN_DID)))

        assertFalse(AttachmentAction.EXPORT in viewModel().also { advanceUntilIdle() }.uiState.value.item!!.actions)
    }

    @Test
    fun `should offer no export for a view-once item of ours either, and ask for none`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.UPLOADED, mediaType = "video/mp4"), senderId = OWN_DID, viewOnce = true)))
        val viewModel = viewModel()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.items.none { AttachmentAction.EXPORT in it.actions })
        viewModel.onShare()
        viewModel.onSave()
        advanceUntilIdle()

        verifyNoInteractions(exportAttachmentUseCase)
        assertNull(viewModel.attachmentExport.state.value.menu)
    }

    @Test
    fun `should offer a received view-once item no forward, reply or sheet`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE), viewOnce = true)))
        whenever(openViewOnceUseCase(any())).thenReturn(true)
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onForwardClick()
        viewModel.onDeleteClick()
        viewModel.onMenuClick()

        val message = viewModel.uiState.value.message!!
        assertFalse(message.canForward)
        assertFalse(message.canReply)
        assertFalse(message.canReact)
        assertNull(viewModel.uiState.value.sheet)
    }

    @Test
    fun `should hand the reply to the chat and replace the viewer with it`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onReplyClick()

        assertEquals(ViewerChatRequest(CONVERSATION, "message-1", ViewerChatAction.REPLY), chatRequests.pending.value)
        verify(navigationHandler).returnToChat(Destinations.chatRoute(CONVERSATION), Destinations.ATTACHMENT_VIEWER_ROUTE)
    }

    @Test
    fun `should stop the video before it lists all media`() = runTest {
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = "video/mp4"))))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onAllMedia()

        verify(closeAttachmentPlayerUseCase).invoke(player)
        verify(navigationHandler).navigate(eq(Destinations.conversationMediaRoute(CONVERSATION)), any())
    }

    @Test
    fun `should delete the message for me and close the viewer`() = runTest {
        whenever(deleteMessagesUseCase.forMe(CONVERSATION, listOf("message-1"))).thenReturn(DeleteForMeResult(removed = 1, kept = 0))
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onDeleteClick()
        assertEquals(ViewerSheet.DELETE, viewModel.uiState.value.sheet)
        viewModel.onDeleteForMe()
        advanceUntilIdle()

        verify(deleteMessagesUseCase).forMe(CONVERSATION, listOf("message-1"))
        verify(navigationHandler).navigateUp()
        assertNull(viewModel.uiState.value.sheet)
    }

    @Test
    fun `should name the sender and the time of the message the item is in`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()

        val message = viewModel.uiState.value.message!!
        assertEquals("Alice Johnson", message.sender)
        assertEquals(1_000L, message.sentAt)
        assertEquals(1600, message.details[ATTACHMENT]?.width)
    }

    @Test
    fun `back leaves the screen`() {
        val viewModel = viewModel(conversationId = "", attachmentId = "")

        viewModel.navigateBack()

        verify(navigationHandler).navigateUp()
    }

    // Paging through the message's items (docs/protocols/attachments.md, "On the device")

    @Test
    fun `should page over the pictures and videos of its own message, starting at the tapped one`() = runTest {
        val album = message(
            attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "a", index = 0),
            attachment(AttachmentKind.VIDEO, TransferState.REMOTE, mediaType = "video/mp4").copy(id = "b", index = 1),
            attachment(AttachmentKind.FILE, TransferState.AVAILABLE, mediaType = "application/pdf").copy(id = "doc", index = 2),
            attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "c", index = 3),
        )
        val other = message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "elsewhere")).copy(id = "message-2", wireId = "message-2")
        givenConversation(messages = listOf(other, album))
        val viewModel = viewModel(attachmentId = "b")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("a", "b", "c"), state.items.map { it.id })
        assertEquals(1, state.index)
        assertEquals("b", state.item?.id)
    }

    @Test
    fun `should make the settled page the item on screen, and take the export and the download from it`() = runTest {
        whenever(downloadAttachmentUseCase(any())).thenReturn(true)
        whenever(exportAttachmentUseCase(ExportAttachmentRequest.Options("c")))
            .thenReturn(ExportAttachmentResult.Offered(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("c.jpg", "image/jpeg"))))
        givenConversation(
            messages = listOf(
                message(
                    attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "a", index = 0),
                    attachment(AttachmentKind.IMAGE, TransferState.REMOTE).copy(id = "b", index = 1),
                    attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "c", index = 2),
                ),
            ),
        )
        val viewModel = viewModel(attachmentId = "a")
        advanceUntilIdle()

        viewModel.onPageSelected(2)
        viewModel.onSave()
        advanceUntilIdle()
        assertEquals("c", (viewModel.attachmentExport.state.value.launch as ExportLaunch.Save).request.attachmentId)

        viewModel.onPageSelected(1)
        viewModel.onDownload()
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.index)
        verify(downloadAttachmentUseCase).invoke(DownloadAttachmentParams("b"))
    }

    @Test
    fun `should close the player of the page left, and start the video it arrives on`() = runTest {
        val second: Player = mock<Player>().also { whenever(it.playbackState).thenReturn(Player.STATE_BUFFERING) }
        whenever(openAttachmentPlayerUseCase(any())).thenReturn(player, second)
        givenConversation(
            messages = listOf(
                message(
                    attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = "video/mp4").copy(id = "a", index = 0),
                    attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = "video/mp4").copy(id = "b", index = 1),
                ),
            ),
        )
        val viewModel = viewModel(attachmentId = "a")
        advanceUntilIdle()
        assertSame(player, viewModel.uiState.value.player)

        viewModel.onPageSelected(1)
        advanceUntilIdle()

        verify(closeAttachmentPlayerUseCase).invoke(player)
        verify(openAttachmentPlayerUseCase).invoke(OpenAttachmentPlayerParams("b", AttachmentKind.VIDEO))
        assertSame(second, viewModel.uiState.value.player)
    }

    @Test
    fun `should ignore a page that is not there`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onPageSelected(5)

        assertEquals(ATTACHMENT, viewModel.uiState.value.item?.id)
    }

    @Test
    fun `should act on the page the screen names, not the one still marked on screen`() = runTest {
        whenever(downloadAttachmentUseCase(any())).thenReturn(true)
        whenever(exportAttachmentUseCase(any())).thenReturn(ExportAttachmentResult.Offered(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("b.jpg", "image/jpeg"))))
        givenConversation(
            messages = listOf(
                message(
                    attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "a", index = 0),
                    attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "b", index = 1),
                ),
            ),
        )
        val viewModel = viewModel(attachmentId = "a")
        advanceUntilIdle()

        viewModel.onSave("b")
        advanceUntilIdle()

        assertEquals("b", (viewModel.attachmentExport.state.value.launch as ExportLaunch.Save).request.attachmentId)
    }

    @Test
    fun `should keep the page when a progress update arrives on it`() = runTest {
        val messages = MutableStateFlow(
            listOf(
                message(
                    attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "a", index = 0),
                    attachment(AttachmentKind.IMAGE, TransferState.DOWNLOADING, transferred = 100).copy(id = "b", index = 1),
                ),
            ),
        )
        givenConversation(messages = messages)
        val viewModel = viewModel(attachmentId = "a")
        advanceUntilIdle()
        viewModel.onPageSelected(1)

        messages.value = listOf(
            message(
                attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "a", index = 0),
                attachment(AttachmentKind.IMAGE, TransferState.DOWNLOADING, transferred = 600).copy(id = "b", index = 1),
            ),
        )
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.index)
        assertEquals("b", viewModel.uiState.value.item?.id)
    }

    @Test
    fun `should offer no export on any page of a whistle thread`() = runTest {
        givenConversation(
            messages = listOf(
                message(
                    attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "a", index = 0),
                    attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).copy(id = "b", index = 1),
                ),
            ),
            type = ConversationType.WHISTLE,
        )
        val viewModel = viewModel(attachmentId = "a")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.items.none { AttachmentAction.EXPORT in it.actions })
        viewModel.onPageSelected(1)
        viewModel.onShare("b")
        advanceUntilIdle()

        verifyNoInteractions(exportAttachmentUseCase)
    }

    @Test
    fun `should list a failed item on page two next to a download on page one`() = runTest {
        givenConversation(
            messages = listOf(
                message(
                    attachment(AttachmentKind.IMAGE, TransferState.DOWNLOADING, transferred = 100).copy(id = "a", index = 0),
                    attachment(AttachmentKind.IMAGE, TransferState.CORRUPT).copy(id = "b", index = 1),
                ),
            ),
        )
        val viewModel = viewModel(attachmentId = "a")
        advanceUntilIdle()

        val items = viewModel.uiState.value.items
        assertEquals(listOf("a", "b"), items.map { it.id })
        assertTrue(items[1].status?.isTerminal == true)
        assertTrue(items[0].status?.isTerminal != true)
    }

    // view once

    @Test
    fun `should take the one look before showing a received view-once photo and delete it when the screen goes`() = runTest {
        whenever(openViewOnceUseCase("message-1")).thenReturn(true)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE), viewOnce = true)))
        val viewModel = viewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.viewOnce)
        assertEquals(ATTACHMENT, state.item?.id)
        assertFalse(AttachmentAction.EXPORT in state.item!!.actions)
        verify(openViewOnceUseCase).invoke("message-1")
        verify(consumeViewOnceUseCase, never()).invoke(any())

        viewModel.onCleared()
        advanceUntilIdle()

        verify(consumeViewOnceUseCase).invoke("message-1")
    }

    @Test
    fun `should show nothing of a view-once photo that was opened before`() = runTest {
        whenever(openViewOnceUseCase("message-1")).thenReturn(false)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE), viewOnce = true)))
        val viewModel = viewModel()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.item)
        assertTrue(viewModel.uiState.value.isMissing)
        viewModel.onCleared()
        advanceUntilIdle()
        verify(consumeViewOnceUseCase, never()).invoke(any())
    }

    @Test
    fun `should refuse a view-once photo in a window that cannot keep it out of a capture and leave it unopened`() = runTest {
        viewOnceCapture.excluded = false
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE), viewOnce = true)))
        val notices = mutableListOf<Int>()
        val viewModel = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.transientMessages.toList(notices) }
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.item)
        assertTrue(viewModel.uiState.value.refusedHere)
        assertEquals(listOf(R.string.attachment_viewer_view_once_capture), notices)
        viewModel.onCleared()
        advanceUntilIdle()
        verifyNoInteractions(openViewOnceUseCase, consumeViewOnceUseCase)
    }

    @Test
    fun `should not ask for the look while the view-once item is still to be downloaded`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.REMOTE), viewOnce = true)))
        val viewModel = viewModel()
        advanceUntilIdle()

        verifyNoInteractions(openViewOnceUseCase)
        assertTrue(AttachmentAction.DOWNLOAD in viewModel.uiState.value.item!!.actions)
    }

    @Test
    fun `should delete a viewed item and close when the viewer leaves the foreground`() = runTest {
        whenever(openViewOnceUseCase("message-1")).thenReturn(true)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE), viewOnce = true)))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onStopped()
        advanceUntilIdle()

        verify(consumeViewOnceUseCase).invoke("message-1")
        verify(navigationHandler).navigateUp()
    }

    @Test
    fun `should leave a viewed item once when the user goes back`() = runTest {
        whenever(openViewOnceUseCase("message-1")).thenReturn(true)
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE), viewOnce = true)))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.navigateBack()
        viewModel.onStopped()
        advanceUntilIdle()

        verify(consumeViewOnceUseCase).invoke("message-1")
        verify(navigationHandler).navigateUp()
    }

    @Test
    fun `should offer no export of our own view-once copy and leave an ordinary item alone`() = runTest {
        givenConversation(messages = listOf(message(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE))))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onStopped()
        viewModel.onCleared()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.viewOnce)
        verifyNoInteractions(openViewOnceUseCase, consumeViewOnceUseCase)
        verify(navigationHandler, never()).navigateUp()
    }

    private fun listenerOf(player: Player): Player.Listener {
        val captor = argumentCaptor<Player.Listener>()
        verify(player).addListener(captor.capture())
        return captor.firstValue
    }

    private suspend fun givenConversation(messages: List<Message>, type: ConversationType = ConversationType.DIRECT) = givenConversation(MutableStateFlow(messages), type)

    private suspend fun givenConversation(messages: MutableStateFlow<List<Message>>, type: ConversationType = ConversationType.DIRECT) {
        whenever(getConversationByIdUseCase(CONVERSATION)).thenReturn(flowOf(conversation().copy(type = type)))
        whenever(getChatMessagesUseCase.holdingAttachment(eq(CONVERSATION), any())).thenAnswer { call ->
            val attachmentId = call.getArgument<String>(1)
            messages.map { list -> list.firstOrNull { message -> message.attachments.any { it.id == attachmentId } } }
        }
    }

    /** What the chat still lacks on this device; null where it is set up. */
    private var chatSetup: ChatSetup? = null

    private val AttachmentViewerUiState.player: Player? get() = (video as Media3Video?)?.player

    private fun viewModel(conversationId: String = CONVERSATION, attachmentId: String = ATTACHMENT) = AttachmentViewerViewModel(
        getChatMessagesUseCase,
        getConversationByIdUseCase,
        downloadAttachmentUseCase,
        exportAttachmentUseCase,
        exportHandoverContracts,
        Media3VoicePlayback(openAttachmentPlayerUseCase, closeAttachmentPlayerUseCase),
        openViewOnceUseCase,
        consumeViewOnceUseCase,
        deleteMessagesUseCase,
        chatRequests,
        viewOnceCapture,
        ObserveChatSetupUseCase { flowOf(chatSetup) },
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        navigationHandler,
        SavedStateHandle(
            mapOf(
                AttachmentViewerViewModel.ARG_CONVERSATION_ID to conversationId,
                AttachmentViewerViewModel.ARG_ATTACHMENT_ID to attachmentId,
            ),
        ),
    ).apply { globalErrorHandler = errorHandler }

    private fun message(vararg attachments: Attachment, senderId: String = PEER_DID, viewOnce: Boolean = false) = Message(
        id = "message-1",
        conversationId = CONVERSATION,
        senderId = senderId,
        content = "",
        timestamp = 1_000L,
        status = MessageStatus.DELIVERED,
        type = MessageType.IMAGE,
        attachments = attachments.toList(),
        viewOnce = viewOnce,
    )

    private fun attachment(kind: AttachmentKind, state: TransferState, mediaType: String = "image/jpeg", transferred: Long = 0) = Attachment(
        id = ATTACHMENT,
        index = 0,
        kind = kind,
        mediaType = mediaType,
        sniffedType = null,
        filename = null,
        size = 1_000,
        width = 1600,
        height = 900,
        durationMs = 5_000,
        transferState = state,
        transferredBytes = transferred,
        peerFetchState = null,
    )

    private fun conversation() = Conversation(
        id = CONVERSATION,
        name = null,
        participants = listOf(
            Participant(OWN_DID, "Me", null, ParticipantRole.OWNER, 0L, isCurrentUser = true),
            Participant(PEER_DID, "Alice Johnson", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private companion object {
        const val CONVERSATION = "conversation-1"
        const val ATTACHMENT = "item-1"
        const val OWN_DID = "did:peer:2.Ez6LSpSelf"
        const val PEER_DID = "did:peer:2.Ez6LSpAlice"
    }
}
