package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.chat.MessageMenuUi
import com.nyx.nyxchat.ui.chat.ReactionChoicesUi
import com.nyx.nyxchat.ui.chat.components.OtherMessageRow
import com.nyx.nyxchat.ui.chat.components.SelectableMessage
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class WindowMessageTest {

    private val done = mutableListOf<String>()
    private val window = WindowMenuState()

    private val menu = MessageMenuUi(
        reactions = ReactionChoicesUi(slots = listOf("👍", "❤️", "😂", "😮", "😢", "🙏"), held = null, onPick = { done += it }, onMore = { done += "more reactions" }),
        onReply = { done += "reply" },
        actions = listOf(MessageAction.COPY, MessageAction.DELETE),
        onAction = { done += it.name },
        onSelect = { done += "select" },
    )

    private var above by mutableStateOf(0.dp)

    private fun message(direction: LayoutDirection = LayoutDirection.Ltr, own: Boolean = false, text: String = "Hello", body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    WindowMenuHost(remember { window }) {
                        Box(Modifier.padding(top = above).width(700.dp).testTag(ROW)) {
                            WindowMessage(menu = { menu }, own = own) { onMenu ->
                                SelectableMessage(selecting = false, selected = false, onStart = { done += "start" }, onToggle = {}, onMenu = onMenu) {
                                    OtherMessageRow(content = text, time = "10:00", startsRun = true)
                                }
                            }
                        }
                    }
                }
            }
        }
        body()
    }

    @Test
    fun `a focused message opens its menu with the menu key and with Shift+F10`() {
        val keys: List<KeyInjectionScope.() -> Unit> = listOf(
            { pressKey(Key(java.awt.event.KeyEvent.VK_CONTEXT_MENU)) },
            { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } },
        )
        keys.forEach { press ->
            message {
                val row = onNode(isFocusable() and hasAnyDescendant(hasText("Hello")), useUnmergedTree = true)
                row.performSemanticsAction(SemanticsActions.RequestFocus)

                row.performKeyInput(press)

                onNodeWithText("Select messages").assertExists()
            }
        }
    }

    @Test
    fun `a menu opened at a point of a window written from the right stands before the point`() = message(LayoutDirection.Rtl) {
        val point = onNodeWithText("Hello").fetchSemanticsNode().boundsInRoot.center
        onNodeWithText("Hello").performMouseInput { rightClick() }

        val menuEnd = onNodeWithText("Copy").fetchSemanticsNode().boundsInRoot.right

        assertTrue("$menuEnd stands after $point", menuEnd <= point.x)
    }

    @Test
    fun `a press of the secondary button opens the menu and starts no selection`() = message {
        onNodeWithText("Hello").performMouseInput { rightClick() }

        listOf("Reply", "Copy", "Select messages", "Delete").forEach { onNodeWithText(it).assertExists() }
        assertEquals(emptyList<String>(), done)
    }

    @Test
    fun `each choice closes the menu and reaches its own handler`() = message {
        listOf("Reply", "Copy", "Select messages", "Delete", "👍").forEach { choice ->
            onNodeWithText("Hello").performMouseInput { rightClick() }
            onNodeWithText(choice).performClick()
            onAllNodesWithText("Select messages").assertCountEquals(0)
        }

        assertEquals(listOf("reply", "COPY", "select", "DELETE", "👍"), done)
    }

    @Test
    fun `the buttons under the pointer leave the row as it was`() = message {
        val before = onNodeWithTag(ROW).getUnclippedBoundsInRoot()

        onNodeWithText("Hello").performMouseInput { moveTo(center) }

        onNodeWithContentDescription("Reply").performClick()
        assertEquals(listOf("reply"), done)
        assertEquals(before, onNodeWithTag(ROW).getUnclippedBoundsInRoot())
    }

    @Test
    fun `React under the pointer offers the quick reactions alone`() = message {
        onNodeWithText("Hello").performMouseInput { moveTo(center) }
        onNodeWithContentDescription("React").performClick()

        onAllNodesWithText("Select messages").assertCountEquals(0)
        onNodeWithText("👍").performClick()

        assertEquals(listOf("👍"), done)
    }

    @Test
    fun `More under the pointer opens the menu`() = message {
        onNodeWithText("Hello").performMouseInput { moveTo(center) }
        onAllNodesWithContentDescription("More options")[0].performClick()

        onNodeWithText("Select messages").assertExists()
    }

    @Test
    fun `what the buttons of a received message open goes back over its bubble`() = message(text = LONG) {
        listOf("React" to "👍", "More options" to "Select messages").forEach { (button, choice) ->
            onNodeWithText(LONG).performMouseInput { moveTo(center) }
            val pressed = onAllNodesWithContentDescription(button)[0]
            val point = pressed.fetchSemanticsNode().boundsInRoot.center
            pressed.performClick()

            val opened = onNodeWithText(choice).fetchSemanticsNode().boundsInRoot
            assertTrue("$button: $opened stands after $point", opened.right <= point.x)
            window.close()
            waitForIdle()
        }
    }

    @Test
    fun `the menu of a short received message starts no earlier than its bubble`() = message {
        onNodeWithText("Hello").performMouseInput { moveTo(center) }
        onAllNodesWithContentDescription("More options")[0].performClick()

        val bubble = window.open!!.anchor.bounds
        val reactions = onNodeWithText("👍").fetchSemanticsNode().boundsInRoot
        val menu = onNodeWithText("Copy").fetchSemanticsNode().boundsInRoot
        assertTrue("$reactions starts before $bubble", reactions.left >= bubble.left)
        assertTrue("$menu does not stand under $bubble", menu.left in bubble.left..bubble.right)
    }

    @Test
    fun `written from the right, More of a received message still opens over its bubble`() = message(LayoutDirection.Rtl, text = LONG) {
        onNodeWithText(LONG).performMouseInput { moveTo(center) }
        val pressed = onAllNodesWithContentDescription("More options")[0]
        val point = pressed.fetchSemanticsNode().boundsInRoot.center
        pressed.performClick()

        val menu = onNodeWithText("Copy").fetchSemanticsNode().boundsInRoot
        assertTrue("$menu stands before $point", menu.left >= point.x)
    }

    @Test
    fun `More of our own message opens from the pointer on`() = message(own = true) {
        onNodeWithText("Hello").performMouseInput { moveTo(center) }
        val pressed = onAllNodesWithContentDescription("More options")[0]
        val point = pressed.fetchSemanticsNode().boundsInRoot.center
        pressed.performClick()

        val menu = onNodeWithText("Copy").fetchSemanticsNode().boundsInRoot
        assertTrue("$menu starts before $point", menu.left >= point.x)
    }

    @Test
    fun `the menu goes when its message moves`() = message {
        onNodeWithText("Hello").performMouseInput { rightClick() }
        onNodeWithText("Select messages").assertExists()

        above = 40.dp

        onAllNodesWithText("Select messages").assertCountEquals(0)
    }

    @Test
    fun `a press beside the reactions closes the menu, one between two choices does not`() = message {
        onNodeWithText("Hello").performMouseInput { rightClick() }
        val copy = onNodeWithText("Copy").getUnclippedBoundsInRoot()

        onRoot().performMouseInput { click(Offset(copy.left.toPx(), copy.top.toPx() - 1.dp.toPx())) }
        onNodeWithText("Select messages").assertExists()

        onRoot().performMouseInput { click(Offset((copy.left + 250.dp).toPx(), copy.top.toPx())) }
        onAllNodesWithText("Select messages").assertCountEquals(0)
    }

    @Test
    fun `a screen reader opens the menu with the long press of the message`() = message {
        onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).performSemanticsAction(SemanticsActions.OnLongClick)

        onNodeWithText("Select messages").assertExists()
    }

    private companion object {
        const val ROW = "row"
        const val LONG = "A message long enough for the menu to fit over its own bubble"
    }
}
