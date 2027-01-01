package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.ui.attachmentviewer.AttachmentViewerContent
import com.nyx.nyxchat.ui.attachmentviewer.AttachmentViewerUiState
import com.nyx.nyxchat.ui.attachmentviewer.LocalViewerLook
import com.nyx.nyxchat.ui.attachmentviewer.ViewerActions
import com.nyx.nyxchat.ui.attachmentviewer.ViewerHeaderUi
import com.nyx.nyxchat.ui.attachmentviewer.ViewerMenuUi
import com.nyx.nyxchat.ui.attachmentviewer.ViewerMessage
import com.nyx.nyxchat.ui.attachmentviewer.ViewerVideoUi
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentOrigin
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.ChatUiState
import com.nyx.nyxchat.ui.chat.LocalDragOver
import com.nyx.nyxchat.ui.chat.LocalMediaPaste
import com.nyx.nyxchat.ui.chat.MessageInputSection
import com.nyx.nyxchat.ui.chat.PendingAttachment
import com.nyx.nyxchat.ui.chat.SendUi
import com.nyx.nyxchat.ui.chat.VoiceCapture
import com.nyx.nyxchat.ui.chat.VoiceMeter
import com.nyx.nyxchat.ui.chat.components.formatMessageTime
import com.nyx.nyxchat.ui.chat.sharedContentOf
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.media.ConversationMediaUiState
import com.nyx.nyxchat.ui.media.LinkEntry
import com.nyx.nyxchat.ui.media.MediaPageUi
import com.nyx.nyxchat.ui.media.MediaTab
import com.nyx.nyxchat.ui.media.TabContent
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalTestApi::class)
class WindowMediaTest {

    private val done = mutableListOf<String>()

    private fun window(content: @Composable () -> Unit, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                WindowModals { WindowMenuHost(remember { WindowMenuState() }, Modifier.size(1000.dp, 800.dp)) { content() } }
            }
        }
        waitForIdle()
        body()
    }

    private fun message(canReply: Boolean, canDelete: Boolean) = ViewerMessage(
        id = "m", sender = "Alex", own = false, sentAt = 0, caption = null, details = emptyMap(), ownDid = null,
        canReply = canReply, canForward = true, canReact = false, canDelete = canDelete, canDeleteForEveryone = false, isWhistle = false,
    )

    private fun header(menu: ViewerMenuUi?, onMore: () -> Unit = { done += "more" }) = ViewerHeaderUi(
        title = "Alex",
        subtitle = "Today · 1 / 2",
        subtitleDescription = null,
        onClose = { done += "close" },
        onSave = { done += "save" },
        onForward = { done += "forward" },
        onMore = onMore,
        menu = menu,
    )

    @Test
    fun `the viewer's header saves, forwards, opens its menu and closes`() = window({ windowViewerLook(0.dp).header(header(menu = null)) }) {
        listOf("Save", "Forward", "More options", "Close").forEach { onNodeWithContentDescription(it).performClick() }

        assertEquals(listOf("save", "forward", "more", "close"), done)
    }

    @Test
    fun `the viewer's menu offers what the message allows, and nothing a computer cannot do`() {
        val actions = ViewerActions(onReply = { done += "reply" })
        var menu by mutableStateOf<ViewerMenuUi?>(null)
        val open = { menu = ViewerMenuUi(message(canReply = true, canDelete = false), actions) { menu = null } }
        window({ windowViewerLook(0.dp).header(header(menu, open)) }) {
            onNodeWithContentDescription("More options").performClick()
            waitForIdle()

            listOf("Share", "Open with", "Show in chat", "Delete").forEach { onNodeWithText(it).assertDoesNotExist() }
            onNodeWithText("Media, links and files").assertExists()
            onNodeWithText("Reply").performClick()

            assertEquals(listOf("reply"), done)
        }
    }

    @Test
    fun `the video's controls play, say where it is and turn the sound off and on`() {
        var muted by mutableStateOf(false)
        window({
            val video = ViewerVideoUi(null, 42_000, muted, { done += "play" }, {}, { muted = !muted })
            windowViewerLook(0.dp).videoControls(video, Modifier)
        }) {
            onNodeWithText("0:42").assertExists()
            onNodeWithContentDescription("Play").performClick()
            onNodeWithContentDescription("Mute").performClick()

            onNodeWithContentDescription("Unmute").assertExists()
            assertEquals(listOf("play"), done)
        }
    }

    @Test
    fun `a view-once item that stays closed says so, and OK leaves`() = window({ windowViewerLook(0.dp).refused { done += "left" } }) {
        onNodeWithText("Open it on your phone").assertExists()

        onNodeWithText("OK").performClick()

        assertEquals(listOf("left"), done)
    }

    private fun photo(name: String) = PendingAttachment("file:/$name", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, name)

    private fun chat(type: ConversationType) = Conversation("chat", "Alex", emptyList(), null, 0, false, 0, 0, type, ConversationStatus.ACTIVE, null)

    private fun sending(
        vararg held: PendingAttachment,
        state: ChatUiState = ChatUiState(conversation = chat(ConversationType.DIRECT)),
        field: TextFieldState = TextFieldState(),
    ) = SendUi(
        state = state.copy(pendingAttachments = held.toList()),
        field = field,
        onRemove = { done += "remove ${it.displayName}" },
        onSendAsFile = { item, on -> done += "file ${item.displayName} $on" },
        onViewOnce = { done += "once $it" },
        onPhotos = {},
        onDocuments = {},
        onMentionPicked = { _, _ -> },
        onSend = { done += "send" },
        onSchedule = null,
    )

    @Test
    fun `nothing held is sent until Send, and Cancel drops all of it`() = window({ WindowSendPanel(sending(photo("a"), photo("b"))) }) {
        onNodeWithText("Send 2 photos").assertExists()
        onNodeWithText("View once").assertDoesNotExist()
        assertEquals(emptyList<String>(), done)

        onNodeWithContentDescription("Remove a").performClick()
        onNodeWithText("Send").performClick()
        onNodeWithText("Cancel").performClick()

        assertEquals(listOf("remove a", "send", "remove a", "remove b"), done)
    }

    @Test
    fun `one photo can go to be seen once`() = window({ WindowSendPanel(sending(photo("a"))) }) {
        onNodeWithText("View once").performClick()

        assertEquals(listOf("once true"), done)
    }

    @Test
    fun `in the caption Enter sends and Shift with it breaks the line`() {
        val send = sending(photo("a"))
        window({ WindowSendPanel(send) }) {
            val caption = onNodeWithContentDescription("Add a caption")
            caption.performTextInput("one")
            caption.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
            caption.performTextInput("two")
            assertEquals("one\ntwo", send.field.text.toString())
            assertEquals(emptyList<String>(), done)

            caption.performKeyInput { pressKey(Key.Enter) }

            assertEquals(listOf("send"), done)
        }
    }

    @Test
    fun `an item that goes to be seen once takes neither a caption nor another item`() {
        val once = ChatUiState(conversation = chat(ConversationType.DIRECT), viewOnce = true)
        window({ WindowSendPanel(sending(photo("a"), state = once)) }) {
            onNodeWithContentDescription("Add a caption").assertIsNotEnabled()
            onNodeWithText("View once").assertExists()
        }
    }

    @Test
    fun `what cannot be seen once waits, with the switch in sight, until the user decides`() {
        val once = ChatUiState(conversation = chat(ConversationType.DIRECT), viewOnce = true)
        window({ WindowSendPanel(sending(photo("a"), photo("b"), state = once)) }) {
            onNodeWithText("Send").performClick()
            assertEquals(emptyList<String>(), done)

            onNodeWithText("View once").performClick()

            assertEquals(listOf("once false"), done)
        }
    }

    @Test
    fun `a caption over the limit of a direct chat says so and cannot be sent`() {
        val long = TextFieldState("x".repeat(AppConstants.Validation.MAX_MESSAGE_LENGTH + 1))
        window({ WindowSendPanel(sending(photo("a"), field = long)) }) {
            onNodeWithText("Message is too long").assertExists()
            onNodeWithText("Send").performClick()
            onNodeWithContentDescription("Add a caption").performKeyInput { pressKey(Key.Enter) }
            assertEquals(emptyList<String>(), done)
        }
    }

    @Test
    fun `only the switch turns photos into files, all of them, those added later too`() {
        var held by mutableStateOf(listOf(photo("a"), photo("b")))
        window({ WindowSendPanel(sending(*held.toTypedArray())) }) {
            onNodeWithText("a").performClick()
            assertEquals(emptyList<String>(), done)

            onNodeWithText("Send as file").performClick()
            assertEquals(listOf("file a true", "file b true"), done)

            done.clear()
            held = listOf(photo("a").copy(sendAsFile = true), photo("c"))
            waitForIdle()
            assertEquals(listOf("file c true"), done)
        }
    }

    @Test
    fun `a paste with the send window open goes to the window's paste`() {
        var pasted = 0
        val paste = Modifier.onPreviewKeyEvent {
            if (it.key == Key.V && it.isCtrlPressed && it.type == KeyEventType.KeyDown) pasted++
            false
        }
        window({ CompositionLocalProvider(LocalMediaPaste provides paste) { WindowSendPanel(sending(photo("a"))) } }) {
            onNode(isFocused()).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.V) } }

            assertEquals(1, pasted)
        }
    }

    @Test
    fun `the members an @ offers stand under the caption, not over it`() {
        val group = ChatUiState(conversation = chat(ConversationType.GROUP), groupMembers = listOf(GroupMember("Mira", "did:m"), GroupMember("Ana", "did:a", nickname = "Mimi")))
        val field = TextFieldState("@Mi")
        window({ WindowSendPanel(sending(photo("a"), state = group, field = field)) }) {
            val caption = onNodeWithContentDescription("Add a caption").getBoundsInRoot()
            val members = onNodeWithContentDescription("Members to mention").getBoundsInRoot()

            assertTrue(members.top >= caption.bottom)
            onNodeWithText("Mimi").assertExists()
        }
    }

    @Test
    fun `a picture picked beside a document still goes the photo way`() {
        val picked = sharedContentOf(listOf("file:/a.JPG", "file:/b.pdf", "file:/c.mov"))

        assertEquals(listOf("file:/a.JPG", "file:/c.mov"), picked.media)
        assertEquals(listOf("file:/b.pdf"), picked.documents)
    }

    @Test
    fun `a notice raised while a modal is open lies over it`() = window({
        ModalFrame(onDismiss = { done += "dismissed" }) { Text("Panel") }
        AboveModals { Text("Notice", Modifier.clickable { done += "notice" }) }
    }) {
        onNodeWithText("Notice").performMouseInput { click() }

        assertEquals(listOf("notice"), done)
    }

    private fun video(id: String) = AttachmentUi(
        id = id, messageId = "m", kind = AttachmentKind.VIDEO, claimedKind = AttachmentKind.VIDEO, mediaType = "video/mp4", sniffedType = null,
        shownMediaType = "video/mp4", typeMismatch = false, aspectRatio = null, durationMs = 42_000, size = 1, name = null, waveform = null,
        state = TransferState.entries.first(), progress = null, isOwn = false, previewRef = null, contentRef = null,
        actions = setOf(AttachmentAction.EXPORT), status = null,
    )

    @Test
    fun `an arrow of the viewer saves what it showed and leaves the keys working`() {
        var played = 0
        val sent = message(canReply = true, canDelete = false)
        val state = AttachmentViewerUiState(item = video("1"), isLoading = false, items = listOf(video("1"), video("2")), message = sent)
        window({
            CompositionLocalProvider(LocalViewerLook provides windowViewerLook(0.dp)) {
                AttachmentViewerContent(state, onBackClick = {}, onTogglePlayback = { played++ }, onDownloadClick = {}, actions = ViewerActions(onSave = { done += "save $it" }))
            }
        }) {
            onNodeWithText(formatMessageTime(sent.sentAt), substring = true).assertExists()

            onNodeWithContentDescription("Next page").performMouseInput { click() }
            waitForIdle()
            onNode(isFocused()).performKeyInput { pressKey(Key.Spacebar) }
            assertEquals(1, played)

            onNodeWithContentDescription("Save").performClick()
            assertEquals(listOf("save 2"), done)
        }
    }

    @Test
    fun `right to left, a click on the video's track is measured from the right`() {
        var sought = -1f
        window({
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                windowViewerLook(0.dp).videoControls(ViewerVideoUi(null, 42_000, false, {}, { sought = it }, {}), Modifier)
            }
        }) {
            onNodeWithContentDescription("Video position").performMouseInput { click(Offset(width * 0.25f, centerY)) }

            assertEquals(0.75f, sought, 0.02f)
        }
    }

    @Test
    fun `files held over the window say where they would go`() {
        val over = MutableStateFlow(false)
        window({ CompositionLocalProvider(LocalDragOver provides over) { Box { WindowDropHint("Alex") } } }) {
            onNodeWithText("Drop to send to Alex").assertDoesNotExist()

            over.value = true
            waitForIdle()

            onNodeWithText("Drop to send to Alex").assertExists()
        }
    }

    @Test
    fun `the composer of an open chat, which takes pictures, can be typed in`() {
        val field = TextFieldState()
        window({
            WindowChatLook(alone = false) {
                MessageInputSection(
                    fieldState = field,
                    onImagesReceived = {},
                    onSendMessage = {},
                    onEditLast = {},
                    onScheduleClick = null,
                    canSendDraft = false,
                    characterLimit = null,
                    isOverLimit = false,
                    showTooLong = false,
                    onFooterHeightChange = {},
                    attachAvailability = AttachmentSendAvailability.Available,
                )
            }
        }) {
            onNode(hasSetTextAction()).performTextInput("Hello")

            assertEquals("Hello", field.text.toString())
        }
    }

    private val recorded = MutableStateFlow(VoiceMeter(12_000, listOf(40, 200)))

    @Test
    fun `while it records hands-free the composer holds the bin, the time and Send`() = window({
        WindowChatLook(alone = false) {
            MessageInputSection(
                fieldState = TextFieldState(),
                onImagesReceived = null,
                onSendMessage = {},
                onEditLast = {},
                onScheduleClick = null,
                canSendDraft = false,
                characterLimit = null,
                isOverLimit = false,
                showTooLong = false,
                onFooterHeightChange = {},
                showsVoiceRecorder = true,
                recorderStarted = true,
                voiceCapture = VoiceCapture.LOCKED,
                voiceMeter = recorded,
                onVoiceCancel = { done += "discard" },
                onVoiceSend = { done += "send" },
            )
        }
    }) {
        onNodeWithText("0:12").assertExists()
        onNodeWithText("Type your message").assertDoesNotExist()

        onNodeWithContentDescription("Cancel recording").performClick()
        onNodeWithContentDescription("Send voice message").performClick()

        assertEquals(listOf("discard", "send"), done)
    }

    @Test
    fun `while the mic is held the composer shows the strip with the cue that a slide cancels, and no bin`() = window({
        WindowChatLook(alone = false) {
            MessageInputSection(
                fieldState = TextFieldState(),
                onImagesReceived = null,
                onSendMessage = {},
                onEditLast = {},
                onScheduleClick = null,
                canSendDraft = false,
                characterLimit = null,
                isOverLimit = false,
                showTooLong = false,
                onFooterHeightChange = {},
                showsVoiceRecorder = true,
                recorderStarted = true,
                voiceCapture = VoiceCapture.HELD,
                voiceMeter = recorded,
            )
        }
    }) {
        mainClock.advanceTimeBy(1_000)

        onNodeWithText("0:12").assertExists()
        onNodeWithContentDescription("Cancel recording").assertDoesNotExist()
        onNodeWithText("Slide to cancel").assertExists()
        onNodeWithText("Type your message").assertDoesNotExist()
    }

    @Test
    fun `no key does anything in the field the strip covers`() {
        var recording by mutableStateOf(false)
        val field = TextFieldState()
        window({
            WindowChatLook(alone = false) {
                MessageInputSection(
                    fieldState = field,
                    onImagesReceived = null,
                    onSendMessage = {},
                    onEditLast = { done += "edit" },
                    onScheduleClick = null,
                    canSendDraft = false,
                    characterLimit = null,
                    isOverLimit = false,
                    showTooLong = false,
                    onFooterHeightChange = {},
                    showsVoiceRecorder = true,
                    recorderStarted = recording,
                    voiceCapture = if (recording) VoiceCapture.LOCKED else VoiceCapture.IDLE,
                )
            }
        }) {
            onNode(hasSetTextAction()).performClick()
            onNode(hasSetTextAction()).performTextInput("Hello")
            // As a send leaves the field
            field.setTextAndPlaceCursorAtEnd("")
            recording = true
            waitForIdle()
            onNode(isFocused()).performKeyInput {
                // Undo: Ctrl here, Cmd on a Mac
                withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) }
                withKeyDown(Key.MetaLeft) { pressKey(Key.Z) }
                pressKey(Key.DirectionUp)
                withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) }
            }

            assertEquals(emptyList<String>(), done)
            assertEquals("", field.text.toString())

            recording = false
            waitForIdle()
            field.setTextAndPlaceCursorAtEnd("Draft")
            recording = true
            waitForIdle()
            recording = false
            waitForIdle()
            assertEquals("Draft", field.text.toString())
        }
    }

    private fun link(id: String, month: Int) = LinkEntry(
        id = id, messageId = id, url = "https://example.org/$id", shown = "https://example.org/$id", host = "example.org", title = "Page $id",
        description = null, hasThumb = false,
        timestamp = LocalDate.of(2001, month, 15).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
    )

    @Test
    fun `links stand under their month, open on a click and copy from their button`() {
        val state = ConversationMediaUiState(tab = MediaTab.LINKS, links = TabContent(listOf(link("new", 3), link("old", 1)), isLoading = false))
        val page = MediaPageUi(
            state = state,
            onBack = { done += "back" },
            onTabSelected = { done += it.name },
            onAttachmentAction = { _, _ -> },
            onFileClick = {},
            onLinkClick = { done += "open $it" },
            onCopyLink = { done += "copy $it" },
            onLoadMore = {},
            modifier = Modifier,
        )
        window({ WindowMediaPage(page, alone = false) }) {
            onNodeWithText("March 2001").assertExists()
            onNodeWithText("January 2001").assertExists()

            onNodeWithText("Page new").performClick()
            onAllNodesWithContentDescription("Copy link").onFirst().performClick()
            onNodeWithText("Files").performClick()
            onNodeWithContentDescription("Back").performClick()

            assertEquals(listOf("open https://example.org/new", "copy https://example.org/new", "FILES", "back"), done)
        }
    }
}
