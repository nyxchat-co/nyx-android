package com.nyx.nyxchat.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Chats, Calls, Whistles and Settings share one header: large at the top of the content, small once it is scrolled. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestNyxChatApplication::class, qualifiers = "w360dp-h640dp-xhdpi")
class TabScreensHeaderTest {

    @Test
    fun `the chat list starts with a large title and shrinks it as the list scrolls`() = shrinksOnScroll("Chats", TabScreens.chats(rows = 30))

    @Test
    fun `the call log starts with a large title and shrinks it as the list scrolls`() = shrinksOnScroll("Calls", TabScreens.calls(rows = 30))

    @Test
    fun `the whistle list starts with a large title and shrinks it as the list scrolls`() = shrinksOnScroll("Whistles", TabScreens.whistles(rows = 30))

    @Test
    fun `settings start with a large title and shrink it as they scroll`() = shrinksOnScroll("Settings", TabScreens.settings())

    @Test
    fun `the filter row of a chosen filter stays under the title as it shrinks, above the rows`() {
        val screen = TabScreens.chats(rows = 30, filter = ChatFilter.UNREAD)
        ComposeSemanticsHost { MyApplicationTheme { screen() } }.use { host ->
            host.advanceTimeBy(LOAD_MILLIS)
            val chip = host.nodeWithText("Unread").boundsInRoot
            val firstRow = host.rowTop("Peer Friend 0")
            assertTrue("the rows start under the chips", firstRow >= chip.bottom)

            host.scrollDown(400f)

            val moved = host.nodeWithText("Unread").boundsInRoot
            assertEquals("up with the header by 20 dp", chip.top - 40f, moved.top, 1f)
            assertTrue("still under the title", moved.top >= host.unmergedNodeWithText("Chats").boundsInRoot.bottom)
        }
    }

    @Test
    fun `a list with no rows or a few keeps the large title`() {
        listOf("Chats" to TabScreens.chats(rows = 2), "Calls" to TabScreens.calls(rows = 0), "Whistles" to TabScreens.whistles(rows = 2)).forEach { (title, screen) ->
            ComposeSemanticsHost { MyApplicationTheme { screen() } }.use { host ->
                host.advanceTimeBy(LOAD_MILLIS)
                val large = host.titleHeight(title)
                host.scrollDown(400f)
                assertEquals(title, large, host.titleHeight(title), 1f)
                assertTrue("$title is large: $large", large > 70f)
            }
        }
    }

    @Test
    fun `the call log offers its menu only when it has an entry`() {
        ComposeSemanticsHost { MyApplicationTheme { TabScreens.calls(rows = 0)() } }.use { host ->
            assertEquals(0, host.nodes().count { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("More options") == true })
        }
        var menuOpen = false
        val calls = TabScreens.calls(rows = 1, onModal = { menuOpen = it })
        ComposeSemanticsHost { MyApplicationTheme { calls() } }.use { host ->
            host.click(host.nodeWithContentDescription("More options"))
            assertTrue(menuOpen)
        }
    }

    /** At xhdpi the large title line is about 88 px high and the small one two thirds of that. */
    private fun shrinksOnScroll(title: String, screen: @Composable () -> Unit) {
        ComposeSemanticsHost { MyApplicationTheme { screen() } }.use { host ->
            host.advanceTimeBy(LOAD_MILLIS)
            val large = host.titleHeight(title)
            assertTrue("large at the top: $large", large > 70f)

            host.scrollDown(400f)

            assertEquals(large * 2 / 3, host.titleHeight(title), 1f)
            val heading = host.unmergedNodes().count { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true && node.config.contains(SemanticsProperties.Heading) }
            assertEquals("one heading", 1, heading)
        }
    }

    private fun ComposeSemanticsHost.rowTop(name: String): Float = nodes().first { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == name } == true }.boundsInRoot.top

    private fun ComposeSemanticsHost.titleHeight(title: String): Float = unmergedNodeWithText(title).boundsInRoot.height

    /** Scrolls the screen's vertical scroller by [pixels], as a finger would, and lets it come to rest. */
    private fun ComposeSemanticsHost.scrollDown(pixels: Float) {
        val scroller = nodes().firstOrNull { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) } ?: return
        scroller.config[SemanticsActions.ScrollBy].action?.invoke(0f, pixels)
        repeat(20) { settle() }
    }

    private companion object {
        /** Past the debounce a list waits before its first rows. */
        const val LOAD_MILLIS = 1_000L
    }
}
