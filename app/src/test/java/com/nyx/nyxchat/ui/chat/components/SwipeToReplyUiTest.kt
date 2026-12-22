package com.nyx.nyxchat.ui.chat.components

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The swipe to reply: past the threshold towards the end of the line it replies, short of it
 * nothing, and the "Reply" action reaches the same place without a gesture. A child that takes the
 * press, as a voice note's seek track does, keeps the drag to itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SwipeToReplyUiTest {

    @Test
    fun `should reply when dragged past the threshold towards the end in LTR`() = withRow { host, calls, at ->
        host.drag(at, dxDp = 90f)

        assertEquals(1, calls.replies)
    }

    @Test
    fun `should not reply when let go short of the threshold`() = withRow { host, calls, at ->
        host.drag(at, dxDp = 30f)

        assertEquals(0, calls.replies)
    }

    @Test
    fun `should not reply to a drag towards the start in LTR`() = withRow { host, calls, at ->
        host.drag(at, dxDp = -90f)

        assertEquals(0, calls.replies)
    }

    @Test
    fun `should mirror in RTL, replying to a leftward drag only`() = withRow(LayoutDirection.Rtl) { host, calls, at ->
        host.drag(at, dxDp = 90f)
        assertEquals(0, calls.replies)

        host.drag(at, dxDp = -90f)
        assertEquals(1, calls.replies)
    }

    @Test
    fun `should do nothing while disabled and offer no Reply action`() = withRow(enabled = false) { host, calls, at ->
        host.drag(at, dxDp = 90f)

        assertEquals(0, calls.replies)
        assertEquals(null, host.replyAction())
    }

    @Test
    fun `should offer a Reply action that replies`() = withRow { host, calls, _ ->
        val action = host.replyAction()

        assertNotNull(action)
        assertEquals("Reply", action!!.label)
        assertTrue(action.action!!.invoke())
        assertEquals(1, calls.replies)
    }

    @Test
    fun `should leave a drag that starts on a child taking the press to that child`() {
        val calls = Calls()
        ComposeSemanticsHost {
            MyApplicationTheme {
                Box(Modifier.swipeToReply(enabled = true, onReply = { calls.replies++ }, style = rememberSwipeToReplyStyle(), mergeDescendants = false).fillMaxWidth().height(ROW_HEIGHT)) {
                    // Stands in for SeekTrack, which consumes the press the moment it lands
                    Box(
                        Modifier.width(CHILD_WIDTH).height(ROW_HEIGHT).pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown().consume()
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                    ) { Text("seek") }
                }
            }
        }.use { host ->
            host.drag(host.nodeWithText("seek").boundsInRoot.center, dxDp = 90f)

            assertEquals(0, calls.replies)
        }
    }

    @Test
    fun `should move the content towards the end, to the right in LTR and to the left in RTL`() {
        withRow(LayoutDirection.Ltr, mergeDescendants = false) { host, _, at ->
            val before = host.nodeWithText("hello").boundsInRoot.left
            host.dragHold(at, dxDp = 90f)
            assertTrue("moved right", host.nodeWithText("hello").boundsInRoot.left > before)
        }
        withRow(LayoutDirection.Rtl, mergeDescendants = false) { host, _, at ->
            val before = host.nodeWithText("hello").boundsInRoot.left
            host.dragHold(at, dxDp = -90f)
            assertTrue("moved left", host.nodeWithText("hello").boundsInRoot.left < before)
        }
    }

    @Test
    fun `should put the Reply action on the focusable merged node of a text row`() = withRow { host, calls, _ ->
        val focusable = host.nodes().first { it.config.getOrNull(SemanticsActions.CustomActions) != null }

        // The node a screen reader lands on holds the text it reads and the action
        assertTrue(focusable.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "hello" } == true)
        assertTrue(focusable.config.getOrNull(SemanticsActions.CustomActions)!!.single().action())
        assertEquals(1, calls.replies)
    }

    @Test
    fun `should keep the tiles of a media row focusable and put the action on the bubble's own node`() {
        val calls = Calls()
        ComposeSemanticsHost {
            MyApplicationTheme {
                Box(
                    Modifier.swipeToReply(
                        enabled = true,
                        onReply = { calls.replies++ },
                        style = rememberSwipeToReplyStyle(),
                        mergeDescendants = false,
                        description = "Ana, 09:14",
                    ).fillMaxWidth().height(ROW_HEIGHT),
                ) {
                    Box(Modifier.width(CHILD_WIDTH).height(ROW_HEIGHT).clickable(onClickLabel = "open") { calls.opened++ }) { Text("tile") }
                }
            }
        }.use { host ->
            val bubble = host.nodes().first { it.config.getOrNull(SemanticsActions.CustomActions) != null }
            assertEquals(listOf("Ana, 09:14"), bubble.config.getOrNull(SemanticsProperties.ContentDescription))
            assertEquals("Reply", bubble.config.getOrNull(SemanticsActions.CustomActions)!!.single().label)
            // The tile is its own node with its own action, not swallowed into the bubble's
            val tile = host.nodeWithText("tile")
            assertNotNull(tile.config.getOrNull(SemanticsActions.OnClick))
            assertTrue(tile.id != bubble.id)
        }
    }

    @Test
    fun `should reply to a swipe that starts on a tile, and still open the tile on a tap`() {
        val calls = Calls()
        ComposeSemanticsHost {
            MyApplicationTheme {
                Box(Modifier.swipeToReply(enabled = true, onReply = { calls.replies++ }, style = rememberSwipeToReplyStyle(), mergeDescendants = false).fillMaxWidth().height(ROW_HEIGHT)) {
                    // A tile as the bubble draws it: a tap handler that consumes the press
                    Box(
                        Modifier.width(CHILD_WIDTH).height(ROW_HEIGHT).pointerInput(Unit) {
                            detectTapGestures { calls.opened++ }
                        },
                    ) { Text("tile") }
                }
            }
        }.use { host ->
            val at = host.nodeWithText("tile").boundsInRoot.center

            host.touch(event(MotionEvent.ACTION_DOWN, at, 0))
            host.touch(event(MotionEvent.ACTION_UP, at, 50))
            assertEquals(1, calls.opened)
            assertEquals(0, calls.replies)

            host.drag(at, dxDp = 90f)
            assertEquals(1, calls.replies)
            assertEquals(1, calls.opened)
        }
    }

    private class Calls {
        var replies = 0
        var opened = 0
    }

    private fun withRow(
        direction: LayoutDirection = LayoutDirection.Ltr,
        enabled: Boolean = true,
        mergeDescendants: Boolean = true,
        block: (ComposeSemanticsHost, Calls, Offset) -> Unit,
    ) {
        val calls = Calls()
        ComposeSemanticsHost {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Box(Modifier.swipeToReply(enabled = enabled, onReply = { calls.replies++ }, style = rememberSwipeToReplyStyle(), mergeDescendants = mergeDescendants).fillMaxWidth().height(ROW_HEIGHT)) {
                        Text("hello")
                    }
                }
            }
        }.use { host -> block(host, calls, host.nodeWithText("hello").boundsInRoot.center) }
    }

    private fun ComposeSemanticsHost.replyAction() = nodes()
        .firstNotNullOfOrNull { node: SemanticsNode -> node.config.getOrNull(SemanticsActions.CustomActions)?.firstOrNull() }
        ?.let { CustomAction(it.label, it.action) }

    private class CustomAction(val label: String, val action: (() -> Boolean)?)

    /** Puts a finger down at [from], moves it [dxDp] in steps, and lifts it. */
    private fun ComposeSemanticsHost.drag(from: Offset, dxDp: Float) {
        val dx = dxDp * view.resources.displayMetrics.density
        touch(event(MotionEvent.ACTION_DOWN, from, 0))
        repeat(STEPS) { step ->
            val x = from.x + dx * (step + 1) / STEPS
            touch(event(MotionEvent.ACTION_MOVE, from.copy(x = x), 16L * (step + 1)))
        }
        touch(event(MotionEvent.ACTION_UP, from.copy(x = from.x + dx), 16L * (STEPS + 1)))
    }

    /** Puts a finger down at [from] and moves it [dxDp] in steps, leaving it down. */
    private fun ComposeSemanticsHost.dragHold(from: Offset, dxDp: Float) {
        val dx = dxDp * view.resources.displayMetrics.density
        touch(event(MotionEvent.ACTION_DOWN, from, 0))
        repeat(STEPS) { step ->
            touch(event(MotionEvent.ACTION_MOVE, from.copy(x = from.x + dx * (step + 1) / STEPS), 16L * (step + 1)))
        }
    }

    private fun event(action: Int, at: Offset, time: Long): MotionEvent {
        val properties = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = at.x
                y = at.y
                pressure = 1f
                size = 1f
            },
        )
        return MotionEvent.obtain(0L, time, action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private companion object {
        val ROW_HEIGHT = 64.dp
        val CHILD_WIDTH = 120.dp
        const val STEPS = 6
    }
}
