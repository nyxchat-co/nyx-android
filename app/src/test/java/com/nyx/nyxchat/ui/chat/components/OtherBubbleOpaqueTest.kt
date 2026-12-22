package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.ui.theme.NyxLightColors
import org.junit.Assert.assertEquals
import org.junit.Test

/** The chat has a wallpaper, so a received bubble is a solid colour, never a translucent fill. */
class OtherBubbleOpaqueTest {

    @Test
    fun receivedBubbleFillIsOpaqueInBothPalettes() {
        assertEquals(1f, MessageItemDefaults.otherBubbleFill(NyxDarkColors).alpha, 0f)
        assertEquals(1f, MessageItemDefaults.otherBubbleFill(NyxLightColors).alpha, 0f)
    }
}
