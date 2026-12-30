package com.nyx.nyxchat.ui.window

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class GoToChatTest {

    private val opened = mutableListOf<String>()
    private var closed = 0

    private fun person(name: String, isMe: Boolean = false) = Participant(userId = name, displayName = name, avatarUrl = null, role = ParticipantRole.MEMBER, joinedAt = 0, isCurrentUser = isMe)

    /** A chat named [id]; a lower [age] stands higher in the list. The first of [members] is us. */
    private fun chat(
        id: String,
        age: Int,
        type: ConversationType = ConversationType.DIRECT,
        members: List<String> = emptyList(),
        hidden: Boolean = false,
        archived: Boolean = false,
    ) = Conversation(
        id = id,
        name = id,
        // A direct chat is named after its other person
        participants = if (type == ConversationType.DIRECT) listOf(person(id)) else members.mapIndexed { index, name -> person(name, isMe = index == 0) },
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_000L - age,
        updatedAt = 1_000L - age,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        isHidden = hidden,
        isArchived = archived,
    )

    private val many = (1..30).map { chat("Chat $it", age = it) }

    private fun panel(chats: List<Conversation>, body: ComposeUiTest.() -> Unit) = panel({ chats }, body = body)

    private fun panel(chats: () -> List<Conversation>, loaded: Boolean = true, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                WindowModals {
                    var shown by remember { mutableStateOf(true) }
                    if (shown) {
                        GoToChat(chats(), loaded, onOpen = { opened += it }, onDismiss = {
                            closed++
                            shown = false
                        })
                    }
                }
            }
        }
        body()
    }

    private fun ComposeUiTest.field() = onNodeWithContentDescription("Go to chat")

    private fun ComposeUiTest.press(key: Key, times: Int = 1) {
        field().performKeyInput { repeat(times) { pressKey(key) } }
        waitForIdle()
    }

    private fun ComposeUiTest.assertChosen(name: String) {
        onNode(isSelected()).assertTextContains(name).assertIsDisplayed()
    }

    @Test
    fun `typing keeps the chats whose name, or a member's, has it, in the order of the list`() {
        val chats = listOf(
            chat("Ana", age = 2),
            chat("Plans", age = 1, type = ConversationType.GROUP, members = listOf("Me Myself", "Anita")),
            chat("Bob", age = 3),
            chat("Old Anton", age = 4, archived = true),
            chat("Whistle about Ana", age = 0, type = ConversationType.WHISTLE),
        )

        listOf(
            "" to listOf("Plans", "Ana", "Bob"),
            "an" to listOf("Plans", "Ana", "Old Anton"),
            " bo " to listOf("Bob"),
            "myself" to emptyList(),
        ).forEach { (query, expected) ->
            assertEquals(query, expected, chatsToGoTo(chats, query).map { it.id })
        }
    }

    @Test
    fun `a hidden chat is neither listed nor found`() {
        val chats = listOf(chat("Ana", age = 1), chat("Secret", age = 0, hidden = true), chat("Secret archive", age = 2, hidden = true, archived = true))

        assertEquals(listOf("Ana"), chatsToGoTo(chats, "").map { it.id })
        assertEquals(emptyList<String>(), chatsToGoTo(chats, "secret").map { it.id })
    }

    @Test
    fun `up and down move the choice and keep it in view, and enter opens it`() = panel(many) {
        field().assertIsFocused()
        assertChosen("Chat 1")
        press(Key.DirectionUp)
        assertChosen("Chat 1")

        press(Key.DirectionDown, times = 20)
        assertChosen("Chat 21")
        press(Key.DirectionUp, times = 15)
        assertChosen("Chat 6")
        field().assertIsFocused()

        press(Key.Enter)

        assertEquals(listOf("Chat 6"), opened)
        assertEquals(1, closed)
    }

    @Test
    fun `typing chooses the first match, and enter opens it`() = panel(many) {
        press(Key.DirectionDown, times = 3)

        field().performTextInput("chat 2")
        waitForIdle()
        assertChosen("Chat 2")
        press(Key.Enter)

        assertEquals(listOf("Chat 2"), opened)
    }

    @Test
    fun `escape closes it and opens nothing`() = panel(many) {
        press(Key.Escape)

        assertEquals(1, closed)
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun `a press on the backdrop closes it`() = panel(many) {
        onAllNodes(isRoot()).onLast().performMouseInput { click(Offset(5f, 5f)) }
        waitForIdle()

        assertEquals(1, closed)
    }

    @Test
    fun `nothing found is said in one line, and enter does nothing`() = panel(many) {
        field().performTextInput("turbine")
        waitForIdle()
        press(Key.DirectionDown)
        press(Key.Enter)

        onNodeWithText("No chats match \"turbine\"").assertIsDisplayed()
        assertEquals(0, closed)
    }

    @Test
    fun `a moving pointer chooses, and rows scrolled under a resting one do not`() = panel(many) {
        onNodeWithText("Chat 3").performMouseInput {
            moveTo(center)
            moveBy(Offset(4f, 0f))
        }
        waitForIdle()
        assertChosen("Chat 3")

        press(Key.DirectionDown, times = 20)

        assertChosen("Chat 23")
    }

    @Test
    fun `a click opens the chat under it`() = panel(many) {
        onNodeWithText("Chat 4").performMouseInput { click() }
        waitForIdle()

        assertEquals(listOf("Chat 4"), opened)
        assertEquals(1, closed)
    }

    @Test
    fun `a group says how many are in it`() = panel(listOf(chat("Plans", age = 1, type = ConversationType.GROUP, members = listOf("Me", "Anita", "Bob")))) {
        onNode(isSelected()).assertTextContains("3 members")
    }

    @Test
    fun `a chat that comes to the top does not take the choice, nor does Tab take the focus`() {
        var chats by mutableStateOf(listOf(chat("Ana", age = 2), chat("Bob", age = 3)))
        panel({ chats }) {
            assertChosen("Ana")
            chats = listOf(chat("Bob", age = 1), chat("Ana", age = 2))
            waitForIdle()

            press(Key.Tab)
            field().assertIsFocused()
            press(Key.Enter)
        }
        assertEquals(listOf("Ana"), opened)
    }

    @Test
    fun `an empty list says there are no chats only once it is the whole list`() {
        panel({ emptyList() }, loaded = false) { onNodeWithText("No chats yet").assertDoesNotExist() }
        panel({ emptyList() }) { onNodeWithText("No chats yet").assertIsDisplayed() }
        panel({ listOf(chat("Old Anton", age = 1, archived = true)) }) { onNodeWithText("No chats yet").assertDoesNotExist() }
    }
}
