package com.nyx.nyxchat.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.setup.stepAfterLevel
import kotlin.test.Test
import kotlin.test.assertEquals

class SetupWindowTest {
    @Test
    fun `the window never opens larger than the free screen`() {
        val laptop = DpSize(1280.dp, 672.dp)
        assertEquals(DpSize(1180.dp, 672.dp), windowSize(small = false, screen = laptop))
        assertEquals(DpSize(640.dp, 480.dp), windowSize(small = true, screen = laptop))
        assertEquals(DpSize(1180.dp, 800.dp), windowSize(small = false, screen = DpSize(1728.dp, 1080.dp)))
    }

    @Test
    fun `the lock screen has the small window of the setup, the app behind it the full one`() {
        assertEquals(listOf(true, true, false), listOf(Destinations.WELCOME, Destinations.LOGIN, Destinations.HOME).map(::hasSmallWindow))
    }

    @Test
    fun `a changed level leads straight to the code, a first choice to the look`() {
        assertEquals(Destinations.LINK_JOIN, stepAfterLevel(isReturn = true))
        assertEquals(Destinations.APPEARANCE_SETUP, stepAfterLevel(isReturn = false))
    }
}
