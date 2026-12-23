package com.nyx.nyxchat.ui.chat.components

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.LinkDetector
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.SearchHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Links in a message's text: a long press opens the row's menu and not the link, and a link keeps a search mark beside it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class LinkTextUiTest {

    private val text = "see https://example.org/a now"

    @Test
    fun `a long press on a link opens the message menu and its release does not open the link, a tap opens it`() {
        val url = "https://example.org/a"
        val link = LinkDetector.TextLink(0, url.length, url, url)
        val opened = mutableListOf<String>()
        val calls = mutableListOf<String>()
        // As in the chat: the menu starts selection, which recomposes the row while the finger is still down
        val selecting = mutableStateOf(false)
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMessage(
                    selecting = selecting.value,
                    selected = false,
                    onStart = {
                        calls += "menu"
                        selecting.value = true
                    },
                    onToggle = {},
                ) {
                    val row by rememberUpdatedState(LocalMessageLongPress.current)
                    val onLongPress = remember<() -> Unit> { { row?.invoke() } }
                    // The link's own click, which takes the press from the row as a LinkAnnotation's does
                    Box(Modifier.linkLongPress(linkAt = { link }, key = link, onLongPress = onLongPress).clickable { opened += url }.size(100.dp)) {
                        Text("link")
                    }
                }
            }
        }.use { host ->
            val at = host.nodeWithText("link").boundsInRoot.center
            fun press(holdMs: Long) {
                val start = SystemClock.uptimeMillis()
                host.touch(MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, at.x, at.y, 0))
                host.advanceTimeBy(holdMs)
                host.touch(MotionEvent.obtain(start, start + holdMs, MotionEvent.ACTION_UP, at.x, at.y, 0))
            }

            press(holdMs = 1_000)
            assertEquals(listOf("menu"), calls)
            assertTrue("a long press must not open the link: $opened", opened.isEmpty())

            selecting.value = false
            host.advanceTimeBy(1_000)
            press(holdMs = 50)
            assertEquals(listOf(url), opened)
            assertEquals(listOf("menu"), calls)
        }
    }

    @Test
    fun `a link and a search mark share one text and the copy action is offered once`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                MessageBodyText(
                    text = text,
                    color = Color.Black,
                    searchQuery = "now",
                    isCurrentSearchMatch = false,
                )
            }
        }.use { host ->
            val node = host.nodes().first { it.config.getOrNull(SemanticsProperties.Text) != null }
            val annotated = node.config[SemanticsProperties.Text].single()

            assertEquals(text, annotated.text)
            assertEquals(1, annotated.getLinkAnnotations(0, text.length).size)
            assertTrue(annotated.spanStyles.any { it.start == text.indexOf("now") && it.end == text.length })
            assertEquals(1, node.config.getOrNull(SemanticsActions.CustomActions)?.size)
        }
    }

    @Test
    fun `a search mark is drawn in the highlight colour, not the blended text colour`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                MessageBodyText(
                    text = text,
                    color = Color.Gray,
                    highlightColor = Color.Black,
                    searchQuery = "now",
                    isCurrentSearchMatch = false,
                )
            }
        }.use { host ->
            val node = host.nodes().first { it.config.getOrNull(SemanticsProperties.Text) != null }
            val mark = node.config[SemanticsProperties.Text].single().spanStyles.single { it.start == text.indexOf("now") }.item

            assertEquals(SearchHighlight.style(Color.Black), mark.copy(textDecoration = null))
        }
    }
}
