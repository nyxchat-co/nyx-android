package com.nyx.nyxchat.ui.theme

import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.domain.model.MessageTextSize
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageTextScaleTest {
    @Test
    fun `each step scales the bubble size and line height by its multiplier`() {
        val expected = mapOf(
            MessageTextSize.SMALL to 0.88f,
            MessageTextSize.NORMAL to 1f,
            MessageTextSize.LARGE to 1.15f,
            MessageTextSize.EXTRA_LARGE to 1.3f,
        )

        expected.forEach { (size, factor) ->
            val style = ChatMessageBody.scaledTo(size)

            assertEquals(ChatTextSize.value * factor, style.fontSize.value, 0.001f)
            assertEquals(19f * factor, style.lineHeight.value, 0.001f)
        }
    }

    @Test
    fun `Normal leaves the style as it was`() {
        assertEquals(ChatMessageBody, ChatMessageBody.scaledTo(MessageTextSize.NORMAL))
        assertEquals(14.5.sp, ChatMessageBody.fontSize)
    }
}
