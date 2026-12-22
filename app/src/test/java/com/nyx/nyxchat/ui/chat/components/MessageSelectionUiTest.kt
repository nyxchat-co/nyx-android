package com.nyx.nyxchat.ui.chat.components

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The frame a message row sits in for selection, and the bar of actions under it: a long press
 * starts selection, a tap in selection toggles and nothing under the layer is operated, the layer
 * is a checkbox to a screen reader, and the bar offers the actions it is given, each calling its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MessageSelectionUiTest {

    @Test
    fun `should start selection on a long press and not on a short touch`() {
        val calls = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMessage(selecting = false, selected = false, onStart = { calls += "start" }, onToggle = { calls += "toggle" }) {
                    Text("hello there")
                }
            }
        }.use { host ->
            touch(host, holdMs = 50)
            assertTrue(calls.isEmpty())

            touch(host, holdMs = 1_000)
            assertEquals(listOf("start"), calls)
        }
    }

    @Test
    fun `should offer selection to a screen reader as an action`() {
        val calls = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMessage(selecting = false, selected = false, onStart = { calls += "start" }, onToggle = {}) {
                    Text("hello there")
                }
            }
        }.use { host ->
            val action = host.nodes().firstNotNullOf { it.config.getOrNull(SemanticsActions.CustomActions) }.single()
            assertEquals("Select message", action.label)
            action.action()

            assertEquals(listOf("start"), calls)
        }
    }

    @Test
    fun `should toggle on a tap while selecting, and be a checkbox that says whether it is selected`() {
        val calls = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMessage(selecting = true, selected = true, onStart = { calls += "start" }, onToggle = { calls += "toggle" }) {
                    Text("hello there")
                }
            }
        }.use { host ->
            val checkbox = host.nodes().first { it.config.getOrNull(SemanticsProperties.Role) != null }
            assertTrue(checkbox.config.getOrNull(SemanticsProperties.Selected) == true)

            host.click(checkbox)
            assertEquals(listOf("toggle"), calls)
        }
    }

    @Test
    fun `should say a row is not selected while selecting`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMessage(selecting = true, selected = false, onStart = {}, onToggle = {}) { Text("hello there") }
            }
        }.use { host ->
            val checkbox = host.nodes().first { it.config.getOrNull(SemanticsProperties.Role) != null }
            assertFalse(checkbox.config.getOrNull(SemanticsProperties.Selected) == true)
        }
    }

    @Test
    fun `should offer the actions it is given, each calling its own callback`() {
        val calls = mutableListOf<MessageAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                MessageActionBar(actions = listOf(MessageAction.COPY, MessageAction.FORWARD, MessageAction.DELETE), onAction = { calls += it })
            }
        }.use { host ->
            host.click(host.nodeWithText("Copy"))
            host.click(host.nodeWithText("Forward"))
            host.click(host.nodeWithText("Delete"))

            assertEquals(listOf(MessageAction.COPY, MessageAction.FORWARD, MessageAction.DELETE), calls)
        }
    }

    /** A finger down on the row for [holdMs], then up. */
    private fun touch(host: ComposeSemanticsHost, holdMs: Long) {
        val start = SystemClock.uptimeMillis()
        host.touch(MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, 20f, 20f, 0))
        host.advanceTimeBy(holdMs)
        host.touch(MotionEvent.obtain(start, start + holdMs, MotionEvent.ACTION_UP, 20f, 20f, 0))
    }

    @Test
    fun `should offer no copy when it is not given`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                MessageActionBar(actions = listOf(MessageAction.DELETE), onAction = {})
            }
        }.use { host ->
            assertFalse(host.hasText("Copy"))
            assertTrue(host.hasText("Delete"))
        }
    }
}
