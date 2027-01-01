package com.nyx.nyxchat.desktop.window

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement.Floating
import androidx.compose.ui.window.WindowPlacement.Maximized
import androidx.compose.ui.window.WindowState
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class HeaderZoomTest {
    private val window = WindowState()
    private var clicks = 0

    private fun inWindow(body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            Box(Modifier.size(300.dp).testTag(WINDOW).zoomByHeader(window)) { Box(Modifier.size(50.dp).clickable { clicks++ }) }
        }
        body()
    }

    private fun ComposeUiTest.doubleClick(at: Offset, button: MouseButton = MouseButton.Primary) {
        onNodeWithTag(WINDOW).performMouseInput { doubleClick(at, button = button) }
        waitForIdle()
    }

    @Test
    fun `a double click on the header fills the screen and the next one gives the size back`() = inWindow {
        doubleClick(HEADER)
        assertEquals(Maximized, window.placement)

        mainClock.advanceTimeBy(1_000)
        doubleClick(HEADER)
        assertEquals(Floating, window.placement)
    }

    @Test
    fun `a button in the header, the content under it, the other mouse button and slow clicks leave the window as it is`() = inWindow {
        doubleClick(Offset(20f, 20f))
        assertEquals(2, clicks)
        doubleClick(Offset(200f, 100f))
        doubleClick(HEADER, MouseButton.Secondary)
        repeat(2) {
            onNodeWithTag(WINDOW).performMouseInput { click(HEADER) }
            mainClock.advanceTimeBy(1_000)
        }

        assertEquals(Floating, window.placement)
    }

    private companion object {
        const val WINDOW = "window"
        val HEADER = Offset(200f, 20f)
    }
}
