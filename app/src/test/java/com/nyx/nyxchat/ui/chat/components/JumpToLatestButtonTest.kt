package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.architecture.LayerSources
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * The jump-to-latest button of a chat: a button with its arrow and its badge, that scales in and out
 * on its own centre, and that is drawn beside the message list's glass backdrop, never inside it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class JumpToLatestButtonTest {

    @Test
    fun `should jump when the button is tapped`() {
        var jumps = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                JumpToLatestOverlay(visible = true, unseenCount = 0, onClick = { jumps++ })
            }
        }.use { host ->
            host.click(host.nodeWithContentDescription("Go to the newest message"))

            assertEquals(1, jumps)
        }
    }

    @Test
    fun `should count the messages that arrived meanwhile on a badge, and draw none when nothing did`() {
        var unseen by mutableStateOf(0)
        ComposeSemanticsHost {
            MyApplicationTheme {
                JumpToLatestOverlay(visible = true, unseenCount = unseen, onClick = {})
            }
        }.use { host ->
            assertTrue(host.nodes().none { it.hasContentDescriptionContaining("unread") })

            unseen = 3
            host.settle()

            assertTrue(host.nodes().any { it.hasContentDescriptionContaining("3 unread") })
        }
    }

    @Test
    fun `should be gone from the screen once it scales away, and back when it appears again`() {
        var visible by mutableStateOf(false)
        ComposeSemanticsHost {
            MyApplicationTheme {
                JumpToLatestOverlay(visible = visible, unseenCount = 0, onClick = {})
            }
        }.use { host ->
            assertTrue(host.nodes().none { it.hasContentDescriptionContaining("newest message") })

            visible = true
            host.settle()
            assertTrue(host.nodes().any { it.hasContentDescriptionContaining("newest message") })

            visible = false
            repeat(SETTLE_ROUNDS) { host.settle() }
            assertTrue(host.nodes().none { it.hasContentDescriptionContaining("newest message") })
        }
    }

    @Test
    fun `should scale on its own centre, growing from nothing without moving sideways`() {
        var visible by mutableStateOf(false)
        ComposeSemanticsHost {
            MyApplicationTheme {
                // As ChatScreen places it: loose constraints at the corner, so the button wraps
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
                    JumpToLatestOverlay(
                        visible = visible,
                        unseenCount = 0,
                        onClick = {},
                    )
                }
            }
        }.use { host ->
            visible = true
            val frames = mutableListOf<Rect>()
            repeat(SETTLE_ROUNDS) {
                host.settle()
                host.nodes().firstOrNull { it.hasContentDescriptionContaining("newest message") }?.let { frames += it.boundsInRoot }
            }

            val widths = frames.map { it.width }
            assertTrue("it grows: ${widths.first()} to ${widths.last()}", widths.first() < widths.last())
            val centres = frames.map { it.center.x }
            assertTrue(
                "its centre stays put while it grows: $centres",
                centres.all { abs(it - centres.last()) < ONE_PIXEL },
            )
        }
    }

    @Test
    fun `should be drawn beside the message list's backdrop, not inside it`() {
        // The glass blurs the scene's state, which the backdrop is the source of; inside the
        // backdrop it would be recorded into the source and blur a picture of itself
        val source = LayerSources.blankComments(LayerSources.file("ui/chat/ChatScreen.kt").readText())
        val sourceCall = source.indexOf("GlassBackdrop(")
        val open = source.indexOf('{', sourceCall)
        val close = matchingBrace(source, open)
        val overlay = source.indexOf("JumpToLatestOverlay(")

        assertTrue("the backdrop is in ChatScreen", sourceCall >= 0 && open > sourceCall && close > open)
        assertTrue("the overlay is drawn in ChatScreen", overlay >= 0)
        assertTrue("the overlay is inside the backdrop", overlay < open || overlay > close)
    }

    private fun matchingBrace(source: String, open: Int): Int {
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return -1
    }

    private fun SemanticsNode.hasContentDescriptionContaining(text: String): Boolean = config
        .getOrNull(SemanticsProperties.ContentDescription)
        ?.any { it.contains(text) } == true

    private companion object {
        const val SETTLE_ROUNDS = 12
        const val ONE_PIXEL = 1.5f
    }
}
