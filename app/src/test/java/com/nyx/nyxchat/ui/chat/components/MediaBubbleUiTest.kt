package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.chat.ReactionChipUi
import com.nyx.nyxchat.ui.chat.ReactionStripUi
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.pow

/**
 * The picture bubbles of a chat: the frame in the picture's own shape, where the time line goes,
 * how wide an edge-to-edge bubble grows, and what a screen narrower than the frame does to it.
 * Robolectric's window is 320 dp wide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MediaBubbleUiTest {

    private val density get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    private fun photo(ratio: Float) = AttachmentAlbumUiTest.photo(1).copy(aspectRatio = ratio)

    private fun SemanticsNode.dpWidth() = size.width / density

    private fun SemanticsNode.dpHeight() = size.height / density

    private fun ComposeSemanticsHost.frame(): SemanticsNode = nodes().single { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open photo" }

    private fun ComposeSemanticsHost.unmergedWithText(text: String): List<SemanticsNode> = unmergedNodes().filter { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }

    private fun SemanticsNode.inside(frame: SemanticsNode): Boolean = boundsInRoot.left >= frame.boundsInRoot.left - 0.5f &&
        boundsInRoot.right <= frame.boundsInRoot.right + 0.5f &&
        boundsInRoot.top >= frame.boundsInRoot.top - 0.5f &&
        boundsInRoot.bottom <= frame.boundsInRoot.bottom + 0.5f

    // Frame

    @Test
    fun `an own portrait photo without a caption has a frame of its own shape with the time inside it, once`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "", time = "14:05", status = MessageStatus.SENT, startsRun = true, media = MediaSummary(listOf(photo(0.75f))))
            }
        }.use { host ->
            val frame = host.frame()
            assertEquals(270f, frame.dpWidth(), 1f)
            assertEquals(360f, frame.dpHeight(), 1f)

            val times = host.unmergedWithText("14:05")
            assertEquals(1, times.size)
            assertTrue(times.single().inside(frame))
        }
    }

    @Test
    fun `the tallest frame a bubble shows is the clamped shape, whole width of it`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "", time = "14:05", status = MessageStatus.SENT, startsRun = true, media = MediaSummary(listOf(photo(0.5f))))
            }
        }.use { host ->
            val frame = host.frame()
            assertEquals(180f, frame.dpWidth(), 1f)
            assertEquals(360f, frame.dpHeight(), 1f)
        }
    }

    @Test
    fun `a received photo in a row narrower than the frame narrows it at the same shape`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                // The outer Box loosens the window's exact width, which a width modifier cannot go under
                Box {
                    Box(Modifier.width(240.dp)) {
                        OtherMessageRow(content = "", time = "14:05", startsRun = true, media = MediaSummary(listOf(photo(4f / 3f))))
                    }
                }
            }
        }.use { host ->
            val frame = host.frame()
            assertTrue("narrower than the 280 dp it asks for: ${frame.dpWidth()}", frame.dpWidth() < 240f)
            assertEquals(4f / 3f, frame.size.width.toFloat() / frame.size.height, 0.02f)
        }
    }

    @Test
    fun `a received text bubble stops short of the opposite gutter`() {
        val words = "word ".repeat(60)
        ComposeSemanticsHost {
            MyApplicationTheme {
                // The outer Box loosens the window's exact width, which a width modifier cannot go under
                Box {
                    Box(Modifier.width(300.dp)) {
                        OtherMessageRow(content = words, time = "14:05", startsRun = true)
                    }
                }
            }
        }.use { host ->
            val text = host.unmergedNodes().single { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("word word") } == true }
            // 300 dp less the row's 20 dp each side, less the 48 dp gutter, less the bubble's 12 dp each side
            assertEquals(188f, text.dpWidth(), 1.5f)
        }
    }

    // Time line

    @Test
    fun `with a caption the time line sits under it, not on the picture`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "the view", time = "14:05", status = MessageStatus.SENT, startsRun = true, media = MediaSummary(listOf(photo(0.75f))))
            }
        }.use { host ->
            val frame = host.frame()
            val time = host.unmergedWithText("14:05").single()
            val caption = host.unmergedWithText("the view").single()

            assertTrue(!time.inside(frame))
            assertTrue(time.boundsInRoot.top >= caption.boundsInRoot.bottom - 0.5f)
            assertTrue(caption.boundsInRoot.top >= frame.boundsInRoot.bottom - 0.5f)
        }
    }

    @Test
    fun `the edited mark and the failed mark go on the picture with the time`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "", time = "14:05", status = MessageStatus.FAILED, startsRun = true, edited = true, media = MediaSummary(listOf(photo(0.75f))))
            }
        }.use { host ->
            val frame = host.frame()
            assertTrue(host.unmergedWithText("Edited").single().inside(frame))
            assertTrue(host.unmergedWithText("14:05").single().inside(frame))
            val failed = host.unmergedNodes().filter { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Not sent") == true }
            assertEquals(1, failed.size)
            assertTrue(failed.single().inside(frame))
        }
    }

    @Test
    fun `a video's length is at the bottom start, the time at the bottom end`() {
        val video = AttachmentAlbumUiTest.video("clip", 1).copy(aspectRatio = 0.75f)
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "", time = "14:05", status = MessageStatus.SENT, startsRun = true, media = MediaSummary(listOf(video)))
            }
        }.use { host ->
            val length = host.unmergedWithText("0:12").single()
            val time = host.unmergedWithText("14:05").single()

            assertTrue(length.boundsInRoot.right <= time.boundsInRoot.left + 0.5f)
            assertEquals(length.boundsInRoot.bottom, time.boundsInRoot.bottom, 12f)
        }
    }

    @Test
    fun `reactions still hang from the lower edge of an edge-to-edge bubble`() {
        val strip = ReactionStripUi(listOf(ReactionChipUi("👍", 2, own = false)))
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "", time = "14:05", status = MessageStatus.SENT, startsRun = true, media = MediaSummary(listOf(photo(0.75f))), reactions = strip)
            }
        }.use { host ->
            val frame = host.frame()
            val chip = host.unmergedWithText("👍").single()
            // The chip straddles the bubble's lower edge: half over it, half below
            assertTrue(chip.boundsInRoot.top < frame.boundsInRoot.bottom)
            assertTrue(chip.boundsInRoot.bottom > frame.boundsInRoot.bottom)
        }
    }

    // Width

    @Test
    fun `a long caption wraps under a narrow picture and leaves no strip of bubble beside it`() {
        val caption = "Look at the view from the hotel balcony tonight, it goes on for the whole evening"
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = caption, time = "14:05", status = MessageStatus.SENT, startsRun = true, media = MediaSummary(listOf(photo(0.5625f))))
            }
        }.use { host ->
            val frame = host.frame()
            val text = host.unmergedWithText(caption).single()

            assertTrue("the caption stays within the picture's width", text.boundsInRoot.right <= frame.boundsInRoot.right + 0.5f)
            assertTrue(text.boundsInRoot.left >= frame.boundsInRoot.left - 0.5f)
        }
    }

    @Test
    fun `an edge-to-edge bubble of one picture is as wide as the picture, of an album the whole bubble`() {
        assertEquals(270f, edgeBubbleMaxWidth(MediaSummary(listOf(photo(0.75f)))).value, 0.01f)
        assertEquals(280f, edgeBubbleMaxWidth(MediaSummary(listOf(photo(2f)))).value, 0.01f)
        assertEquals(280f, edgeBubbleMaxWidth(MediaSummary(listOf(photo(0.75f), photo(0.75f)))).value, 0.01f)
    }

    // Drawing

    @Test
    fun `a lone picture is drawn whole, a cell of an album fills its slot`() {
        assertEquals(ContentScale.Fit, mediaContentScale(cell = false))
        assertEquals(ContentScale.Crop, mediaContentScale(cell = true))
    }

    // Legibility

    @Test
    fun `white on the scrim over a pure white photo reads at 4_5 to 1 or better`() {
        val scrim = AttachmentBubbleDefaults.META_SCRIM_ALPHA
        // Black at the scrim's opacity over white: each channel is 1 - alpha
        val backdrop = 1f - scrim
        val ratio = (1f + 0.05f) / (luminance(backdrop) + 0.05f)
        assertTrue("contrast $ratio", ratio >= 4.5f)
    }

    private fun luminance(channel: Float): Float = if (channel <= 0.03928f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)
}
