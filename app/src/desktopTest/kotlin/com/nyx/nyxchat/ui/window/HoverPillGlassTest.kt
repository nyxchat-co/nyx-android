package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.chat.LocalBubbleModifier
import com.nyx.nyxchat.ui.chat.MessageMenuUi
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.glassGround
import com.nyx.nyxchat.ui.components.rememberGlassHaze
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class HoverPillGlassTest {

    private val menu = MessageMenuUi(reactions = null, onReply = {}, actions = emptyList(), onAction = {}, onSelect = {})

    @Test
    fun `the buttons under the pointer blur the wallpaper behind them`() = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                val ground = rememberGlassHaze()
                val colors = NyxTheme.colors
                GlassScene {
                    Box(Modifier.size(400.dp, 80.dp).testTag(CHAT)) {
                        Box(
                            Modifier.matchParentSize().glassGround(ground).background(colors.background).drawBehind {
                                for (x in 0 until size.width.toInt() step 2 * STRIPE) drawRect(colors.content, Offset(x.toFloat(), 0f), Size(STRIPE.toFloat(), size.height))
                            },
                        )
                        GlassBackdrop(Modifier.matchParentSize()) {
                            WindowMessage(menu = { menu }, own = false, ground = ground) {
                                Box(Modifier.fillMaxWidth().height(80.dp)) {
                                    Box(LocalBubbleModifier.current.align(Alignment.CenterStart).size(100.dp, 40.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        val chat = onNodeWithTag(CHAT)
        chat.performMouseInput { moveTo(Offset(350f, 5f)) }
        waitForIdle()

        val picture = chat.captureToImage().toPixelMap()

        assertTrue("the stripes stand sharp beside the buttons", picture.contrast(300..340) > 0.9f)
        // Under the top edge of the pill, above its icons
        assertTrue("the stripes show through: ${picture.contrast(130..160)}", picture.contrast(130..160) < 0.03f)
    }

    /** The largest step between neighbouring pixels of one line. */
    private fun PixelMap.contrast(columns: IntRange): Float = columns.zipWithNext().maxOf { (a, b) -> abs(this[a, LINE].red - this[b, LINE].red) }

    private companion object {
        const val CHAT = "chat"
        const val STRIPE = 6
        const val LINE = 25
    }
}
