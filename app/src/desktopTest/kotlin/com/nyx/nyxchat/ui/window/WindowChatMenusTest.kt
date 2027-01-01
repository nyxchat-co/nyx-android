package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.chat.AttachMenuUi
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.chat.ChatMenuUi
import com.nyx.nyxchat.ui.chat.ChatSelectionUi
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class WindowChatMenusTest {

    private val done = mutableListOf<String>()

    private fun conversation(type: ConversationType, muted: Boolean) = Conversation(
        id = "chat",
        name = "Alex",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        mutedUntil = if (muted) Long.MAX_VALUE else null,
    )

    private fun entry(name: String): () -> Unit = { done += name }

    private fun chatMenu(type: ConversationType, muted: Boolean = false, headerCalls: Boolean = false, full: Boolean = true, useHere: Boolean = false) = ChatMenuUi(
        conversation = conversation(type, muted),
        callEntry = if (type == ConversationType.WHISTLE || type == ConversationType.NOTE_TO_SELF) ChatCallEntry.Hidden else ChatCallEntry.Ready,
        headerCalls = headerCalls,
        timerSecs = 0,
        onCall = { done += it.name },
        onSearch = entry("search"),
        onMedia = entry("media"),
        onTimer = entry("timer").takeIf { full },
        onContactInfo = entry("contact").takeIf { full && type == ConversationType.DIRECT },
        onBlock = entry("block").takeIf { type == ConversationType.DIRECT },
        onReport = entry("report").takeIf { type == ConversationType.DIRECT || type == ConversationType.GROUP },
        onCloseWhistle = entry("close").takeIf { type == ConversationType.WHISTLE },
        onLeaveGroup = entry("leave").takeIf { type == ConversationType.GROUP },
        onUseHere = entry("here").takeIf { useHere },
        onAction = { done += it.name },
        onDismiss = entry("dismissed"),
    )

    private fun window(menu: @Composable (LayoutCoordinates) -> Unit, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                WindowMenuHost(remember { WindowMenuState() }, Modifier.size(900.dp, 800.dp)) {
                    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    Box(Modifier.size(40.dp).onGloballyPositioned { place = it })
                    place?.let { menu(it) }
                }
            }
        }
        body()
    }

    private fun ComposeUiTest.choices(label: String): List<String> = onAllNodes(hasClickAction() and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label)))
        .fetchSemanticsNodes()
        .sortedBy { it.positionInRoot.y }
        .map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().first().text }

    @Test
    fun `the chat menu offers what the chat takes, in the drawn order`() {
        val cases = listOf(
            chatMenu(ConversationType.DIRECT, headerCalls = true) to
                listOf("Media, links and files", "Disappearing messages", "Contact info", "Mute", "Block", "Report", "Delete"),
            chatMenu(ConversationType.GROUP, muted = true) to
                listOf("Voice call", "Video call", "Media, links and files", "Disappearing messages", "Unmute", "Report", "Leave group", "Delete"),
            chatMenu(ConversationType.WHISTLE, full = false) to listOf("Media, links and files", "Mute", "Close whistle", "Delete"),
            chatMenu(ConversationType.NOTE_TO_SELF, full = false) to listOf("Media, links and files", "Delete"),
            chatMenu(ConversationType.NOTE_TO_SELF, full = false, useHere = true) to listOf("Use on this device", "Media, links and files", "Delete"),
        )

        cases.forEach { (ui, expected) ->
            window({ WindowChatMenu(ui, alone = false, place = it) }) {
                assertEquals(expected, choices("More options"))
            }
        }
    }

    @Test
    fun `alone in a narrow window the search is in the menu, and a choice reaches its handler`() = window({
        WindowChatMenu(chatMenu(ConversationType.DIRECT, headerCalls = true), alone = true, place = it)
    }) {
        onNodeWithText("Search").performClick()
        waitForIdle()

        assertEquals(listOf("search", "dismissed"), done)
    }

    @Test
    fun `the attach menu leaves out what cannot be attached`() = window({
        WindowAttachMenu(AttachMenuUi(onCamera = null, onPhotos = entry("photos"), onFiles = entry("files"), onDismiss = entry("dismissed")), it)
    }) {
        assertEquals(listOf("Photos", "Files"), choices("Attach"))

        onNodeWithText("Files").performClick()
        waitForIdle()

        assertEquals(listOf("files", "dismissed"), done)
    }

    @Test
    fun `the selection header counts and offers its actions`() = runComposeUiTest {
        val selection = ChatSelectionUi(count = 2, actions = listOf(MessageAction.FORWARD, MessageAction.DELETE), onAction = { done += it.name }, onExit = entry("exit"))
        setContent { MyApplicationTheme { WindowSelectionHeader(selection, alone = false, windowButtons = 0.dp) } }

        onNodeWithText("2 selected").assertExists()
        listOf("Forward", "Delete", "Cancel selection").forEach { onNodeWithContentDescription(it).performClick() }

        assertEquals(listOf("FORWARD", "DELETE", "exit"), done)
    }

    @Test
    fun `the selection header holds the focus and shows its count in the narrowest window`() = runComposeUiTest {
        val selection = ChatSelectionUi(count = 1, actions = MessageAction.entries, onAction = {}, onExit = entry("exit"))
        setContent {
            MyApplicationTheme {
                Box(Modifier.width(420.dp)) { WindowSelectionHeader(selection, alone = true, windowButtons = 80.dp) }
            }
        }

        // The window's Escape is heard only while something in the chat has the focus
        onNodeWithContentDescription("Cancel selection").assertIsFocused()
        assertTrue(onNodeWithText("1 selected").getUnclippedBoundsInRoot().run { right - left } > 60.dp)
    }
}
