package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class WindowNoticesTest {
    @Test
    fun `a notice blurs the window under it`() = runComposeUiTest {
        val notifier = InAppNotifier()
        setContent {
            MyApplicationTheme {
                val colors = NyxTheme.colors
                GlassScene {
                    WindowNotices(notifier, Modifier.size(400.dp, 200.dp).testTag(WINDOW)) {
                        Box(
                            Modifier.fillMaxSize().background(colors.background).drawBehind {
                                // Dark on the left and light on the right, so a glass with nothing behind it is told from a blurred one
                                drawRect(colors.content, Offset(size.width / 2, 0f), Size(size.width / 2, size.height))
                                for (x in 0 until size.width.toInt() step 2 * STRIPE) drawRect(colors.content, Offset(x.toFloat(), 0f), Size(STRIPE.toFloat(), size.height))
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()
        notifier.success(R.string.settings_name_saved)
        waitUntil { onAllNodesWithText("saved", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()

        val picture = onNodeWithTag(WINDOW).captureToImage().toPixelMap()

        assertTrue("the stripes stand sharp under the notice", picture.contrast(40..160, UNDER_NOTICE) > 0.9f)
        assertTrue("no stripe stands sharp in the notice: ${picture.contrast(40..160, IN_NOTICE)}", picture.contrast(40..160, IN_NOTICE) < 0.1f)
        val (dark, light) = picture[100, IN_NOTICE].red to picture[300, IN_NOTICE].red
        assertTrue("the light half shows through: $dark, $light", light - dark > 0.2f)
    }

    @Test
    fun `a notice in a wide window is a short card under the top edge`() = runComposeUiTest {
        val notifier = InAppNotifier()
        setContent { MyApplicationTheme { GlassScene { WindowNotices(notifier, Modifier.size(1_000.dp, 200.dp)) {} } } }
        waitForIdle()
        notifier.success(R.string.settings_name_saved)
        waitUntil { onAllNodesWithText("saved", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()

        val card = onNode(hasText("saved", substring = true, ignoreCase = true)).getUnclippedBoundsInRoot()

        assertTrue("$card", card.right - card.left <= 440.dp && card.top >= 20.dp)
        assertEquals(500f, (card.left + card.right).value / 2, 1f)
    }

    /** The largest step between neighbouring pixels of one line. */
    private fun PixelMap.contrast(columns: IntRange, line: Int): Float = columns.zipWithNext().maxOf { (a, b) -> abs(this[a, line].red - this[b, line].red) }

    private companion object {
        const val WINDOW = "window"
        const val STRIPE = 6

        // Under the top edge of the notice, above its text
        const val IN_NOTICE = 34
        const val UNDER_NOTICE = 190
    }
}
