package com.nyx.nyxchat.ui.attachmentviewer

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.components.ReactionPickerBar
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the viewer's menu and its quick-reaction bar offer of the message on screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentViewerChromeUiTest {

    private val labels = listOf(
        "Reply", "Forward", "Share", "Save", "Open with…", "Show in chat", "Media, links and files", "Info", "Delete",
    )

    @Test
    fun `should list every action of the message in order with Delete last, each only where it is offered`() {
        val offered = listOf(
            message(canReply = true, canForward = true, canDelete = true) to video(AttachmentAction.EXPORT),
            message(canReply = false, canForward = false, canDelete = false) to video(),
        ).map { (message, item) ->
            ComposeSemanticsHost { MyApplicationTheme { ViewerMenu(message, item, ViewerActions(onShowInChat = {})) } }.use { host ->
                labels.filter(host::hasText).sortedBy { label ->
                    host.nodes().indexOfFirst { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
                }
            }
        }

        assertEquals(labels, offered[0])
        assertEquals(listOf("Show in chat", "Media, links and files", "Info"), offered[1])
    }

    @Test
    fun `should offer Show in chat only to a viewer opened from outside the chat`() {
        val offered = listOf(false, true).map { fromChat ->
            val actions = ViewerActions(onShowInChat = {}.takeUnless { fromChat })
            ComposeSemanticsHost { MyApplicationTheme { ViewerMenu(message(), null, actions) } }.use { it.hasText("Show in chat") }
        }

        assertEquals(listOf(true, false), offered)
    }

    @Test
    fun `should hand the emoji picked in the bar to the reaction`() {
        val picked = mutableListOf<String>()
        val state = AttachmentViewerUiState(isLoading = false, message = message(canReact = true))
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentViewerContent(
                    state = state,
                    onBackClick = {},
                    onTogglePlayback = {},
                    onDownloadClick = {},
                    reactions = { ReactionPickerBar(slots = listOf("👍", "❤️"), held = null, onPick = { picked += it }, onMore = {}) },
                )
            }
        }.use { host ->
            host.click(host.nodeWithText("❤️"))

            assertEquals(listOf("❤️"), picked)
        }
    }

    private fun message(canReply: Boolean = false, canForward: Boolean = false, canDelete: Boolean = false, canReact: Boolean = false) = ViewerMessage(
        id = "m1",
        sender = "Ana",
        own = false,
        sentAt = 0L,
        caption = null,
        details = emptyMap(),
        ownDid = "did:me",
        canReply = canReply,
        canForward = canForward,
        canReact = canReact,
        canDelete = canDelete,
        canDeleteForEveryone = false,
        isWhistle = false,
    )

    private fun video(vararg actions: AttachmentAction) = AttachmentUi(
        id = "a1",
        messageId = "m1",
        kind = AttachmentKind.VIDEO,
        claimedKind = AttachmentKind.VIDEO,
        mediaType = "video/mp4",
        sniffedType = null,
        shownMediaType = "video/mp4",
        typeMismatch = false,
        aspectRatio = null,
        durationMs = null,
        size = 1L,
        name = null,
        waveform = null,
        state = TransferState.AVAILABLE,
        progress = null,
        isOwn = false,
        previewRef = null,
        contentRef = null,
        actions = actions.toSet(),
        status = null,
    )
}
