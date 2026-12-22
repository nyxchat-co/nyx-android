package com.nyx.nyxchat.architecture

import com.nyx.nyxchat.ui.chat.WALLPAPER_ALPHA_DARK
import com.nyx.nyxchat.ui.chat.WALLPAPER_ALPHA_LIGHT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatWallpaperTest {

    @Test
    fun `the wallpaper alpha is 0_07 in the dark theme and 0_08 in the light one`() {
        assertEquals(0.07f, WALLPAPER_ALPHA_DARK, 0f)
        assertEquals(0.08f, WALLPAPER_ALPHA_LIGHT, 0f)
    }

    @Test
    fun `the chat screen draws the wallpaper`() {
        val uses = LayerSources.scanLayer("ui", Regex("chatWallpaper\\("))
            .filter { it.path == "ui/chat/ChatScreen.kt" }

        assertTrue("ChatScreen must draw the wallpaper", uses.isNotEmpty())
    }
}
