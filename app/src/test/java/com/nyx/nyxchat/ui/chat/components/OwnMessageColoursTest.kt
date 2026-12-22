package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.ui.theme.NyxLightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The text of one's own bubble is the palette's content colour: the bubble is the accent at a
 * fraction of its alpha over the background, so white on it reads only in the dark palette. The
 * theme's `onPrimary`, which is white in both, would leave the light bubble at about 1.4:1.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class OwnMessageColoursTest {

    private fun textColors(mode: ThemeMode): Pair<Color, Color> {
        var body: Color? = null
        var time: Color? = null
        ComposeSemanticsHost {
            MyApplicationTheme(themeMode = mode) {
                OwnMessageRow(content = "see you at nine", time = "10:00", status = MessageStatus.SENT, startsRun = true)
            }
        }.use { host ->
            body = host.unmergedNodeWithText("see you at nine").textColor()
            time = host.unmergedNodeWithText("10:00").textColor()
        }
        return body!! to time!!
    }

    private fun SemanticsNode.textColor(): Color {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single().layoutInput.style.color
    }

    @Test
    fun `should draw the body and the time in Ink on the light bubble`() {
        val (body, time) = textColors(ThemeMode.LIGHT)

        assertEquals(NyxLightColors.content, body)
        assertEquals(NyxLightColors.content.copy(alpha = MessageItemDefaults.META_ALPHA), time)
        NyxLightColors.accentStops.forEachIndexed { i, stop ->
            assertTrue("body on accent stop $i", contrast(body, stop.over(NyxLightColors.background)) >= 4.5)
        }
    }

    @Test
    fun `should draw the body and the time in white on the dark bubble, as before`() {
        val (body, time) = textColors(ThemeMode.DARK)

        assertEquals(NyxDarkColors.content, body)
        assertEquals(Color.White, body)
        assertEquals(NyxDarkColors.content.copy(alpha = MessageItemDefaults.META_ALPHA), time)
    }

    private fun Color.over(background: Color) = Color(
        red = red * alpha + background.red * (1 - alpha),
        green = green * alpha + background.green * (1 - alpha),
        blue = blue * alpha + background.blue * (1 - alpha),
    )

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun luminance(c: Color): Double {
        fun lin(v: Float) = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
    }
}
