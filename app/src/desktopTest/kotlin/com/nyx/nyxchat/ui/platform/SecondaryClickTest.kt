package com.nyx.nyxchat.ui.platform

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.components.SelectableMessage
import com.nyx.nyxchat.ui.chat.components.exportLongPress
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a right click opens is what a long press opens: the same callback of the same component, nothing more. */
@OptIn(ExperimentalTestApi::class)
class SecondaryClickTest {
    private fun SemanticsNodeInteraction.longPress() = performTouchInput { longClick() }

    private fun SemanticsNodeInteraction.rightClicked() = performMouseInput { rightClick() }

    private fun themed(body: ComposeUiTest.() -> Unit, content: @androidx.compose.runtime.Composable () -> Unit) = runComposeUiTest {
        setContent { MyApplicationTheme { content() } }
        body()
    }

    @Test
    fun `a right click calls what the element calls on a long press`() {
        val calls = mutableListOf<String>()
        themed({
            onNodeWithTag(TILE).longPress()
            onNodeWithTag(TILE).rightClicked()
        }) {
            Box(
                Modifier.testTag(TILE).size(100.dp)
                    .pointerInput(Unit) { detectTapGestures(onLongPress = { calls += "menu" }) }
                    .onSecondaryClick { calls += "menu" },
            )
        }

        assertEquals(listOf("menu", "menu"), calls)
    }

    @Test
    fun `the primary button does not open the menu`() {
        var opened = 0
        themed({ onNodeWithTag(TILE).performMouseInput { click() } }) {
            Box(Modifier.testTag(TILE).size(100.dp).onSecondaryClick { opened++ })
        }

        assertEquals(0, opened)
    }

    @Test
    fun `a chat row opens the same menu for the same conversation on both`() {
        val chat = conversation()
        val opened = mutableListOf<Conversation>()
        themed({
            onNodeWithTag(ROW).longPress()
            onNodeWithTag(ROW).rightClicked()
        }) {
            ChatItem(chat, onClick = {}, onLongClick = { opened += it }, modifier = Modifier.testTag(ROW))
        }

        assertEquals(listOf(chat, chat), opened)
    }

    @Test
    fun `a message starts its selection on both`() {
        var started = 0
        themed({
            onNodeWithTag(MESSAGE).longPress()
            onNodeWithTag(MESSAGE).rightClicked()
        }) {
            SelectableMessage(selecting = false, selected = false, onStart = { started++ }, onToggle = {}, modifier = Modifier.testTag(MESSAGE)) {
                Text("Hello")
            }
        }

        assertEquals(2, started)
    }

    @Test
    fun `an attachment in a message opens its export menu and the message does not start a selection`() {
        val item = attachment()
        val actions = mutableListOf<AttachmentAction>()
        var started = 0
        themed({ onNodeWithTag(TILE).rightClicked() }) {
            SelectableMessage(selecting = false, selected = false, onStart = { started++ }, onToggle = {}) {
                Box(Modifier.testTag(TILE).size(100.dp).exportLongPress(item, "More") { _, action -> actions += action })
            }
        }

        assertEquals(listOf(AttachmentAction.EXPORT), actions)
        assertEquals(0, started)
    }

    private fun conversation(): Conversation {
        val now = System.currentTimeMillis()
        return Conversation(
            id = "1",
            name = "Team Chat",
            participants = listOf(
                Participant("me", "Me", null, ParticipantRole.OWNER, now, true),
                Participant("friend", "Friend", null, ParticipantRole.MEMBER, now, false),
            ),
            lastMessage = Message("m1", "1", "me", "Hello", now, MessageStatus.DELIVERED, MessageType.TEXT),
            unreadCount = 0,
            isPinned = false,
            createdAt = now,
            updatedAt = now,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        )
    }

    private fun attachment() = AttachmentUi(
        id = "a1",
        messageId = "m1",
        kind = AttachmentKind.FILE,
        claimedKind = AttachmentKind.FILE,
        mediaType = "application/pdf",
        sniffedType = null,
        shownMediaType = "application/pdf",
        typeMismatch = false,
        aspectRatio = null,
        durationMs = null,
        size = 10,
        name = "a.pdf",
        waveform = null,
        state = TransferState.UPLOADED,
        progress = null,
        isOwn = true,
        previewRef = null,
        contentRef = null,
        actions = setOf(AttachmentAction.EXPORT),
        status = null,
    )

    private companion object {
        const val TILE = "tile"
        const val ROW = "row"
        const val MESSAGE = "message"
    }
}
