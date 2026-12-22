package com.nyx.nyxchat.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.components.SELECTED_ROW_ALPHA
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class HoverIndicationTest {
    private fun runHover(clickable: Boolean, assertions: (rest: Color, hovered: Color, expected: Color) -> Unit) = runComposeUiTest {
        lateinit var colors: NyxColors
        setContent {
            MyApplicationTheme {
                colors = NyxTheme.colors
                val tile = Modifier.size(40.dp).testTag("tile").background(colors.background)
                Box(if (clickable) tile.clickable {} else tile)
            }
        }
        val tile = onNodeWithTag("tile")
        val rest = tile.captureToImage().toPixelMap()[20, 20]
        tile.performMouseInput { moveTo(center) }
        waitForIdle()
        val hovered = tile.captureToImage().toPixelMap()[20, 20]
        assertions(rest, hovered, colors.content.copy(alpha = SELECTED_ROW_ALPHA / 2).compositeOver(colors.background))
    }

    @Test
    fun `a clickable under the pointer takes half the selected row tint`() = runHover(clickable = true) { rest, hovered, expected ->
        assertEquals(rest.compositeOver(Color.Black).alpha, 1f, 0f)
        assertEquals(expected.red, hovered.red, 0.01f)
        assertEquals(expected.green, hovered.green, 0.01f)
        assertEquals(expected.blue, hovered.blue, 0.01f)
    }

    @Test
    fun `an element that is not clickable stays as it was`() = runHover(clickable = false) { rest, hovered, _ ->
        assertEquals(rest, hovered)
    }
}
