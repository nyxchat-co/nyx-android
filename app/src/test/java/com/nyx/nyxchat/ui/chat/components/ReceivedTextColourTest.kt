package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.ui.theme.NyxLightColors
import org.junit.Assert.assertEquals
import org.junit.Test

/** Received text is dimmed by blending, not by alpha, so colour emoji drawn in it keep their colours. */
class ReceivedTextColourTest {

    @Test
    fun dimmedTextIsTheOpaqueBlendOverTheBubble() {
        listOf(NyxDarkColors, NyxLightColors).forEach { colors ->
            val fill = MessageItemDefaults.otherBubbleFill(colors)
            val text = MessageItemDefaults.dimmedText(colors.content, fill)
            assertEquals(1f, text.alpha, 0f)
            assertEquals(colors.content.copy(alpha = MessageItemDefaults.BODY_ALPHA).compositeOver(fill), text)
        }
    }

    @Test
    fun withoutBackdropTheTextStaysTranslucent() {
        assertEquals(MessageItemDefaults.BODY_ALPHA, MessageItemDefaults.dimmedText(Color.White).alpha, 0.01f)
    }
}
