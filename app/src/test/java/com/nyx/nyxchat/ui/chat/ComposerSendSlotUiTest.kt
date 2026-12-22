package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The send button stays level with the field's last line when a long draft grows the field. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class ComposerSendSlotUiTest {

    private class Bounds(val sendTop: Float, val sendBottom: Float, val fieldTop: Float, val fieldBottom: Float)

    private fun measure(draft: String): Bounds = ComposeSemanticsHost {
        MyApplicationTheme {
            MessageInputSection(
                fieldState = TextFieldState(draft),
                onImagesReceived = null,
                onSendMessage = {},
                onEditLast = {},
                onScheduleClick = null,
                canSendDraft = true,
                characterLimit = null,
                isOverLimit = false,
                showTooLong = false,
                onFooterHeightChange = {},
            )
        }
    }.use { host ->
        host.settle()
        val nodes = host.nodes()
        val send = nodes.single { it.config.getOrNull(SemanticsProperties.TestTag) == NyxTestTags.SEND_MESSAGE_FAB }.boundsInRoot
        val field = nodes.first { it.config.getOrNull(SemanticsProperties.EditableText) != null }.boundsInRoot
        Bounds(send.top, send.bottom, field.top, field.bottom)
    }

    @Test
    fun `the send button keeps the bottom of the field when the draft has many lines`() {
        val one = measure("hello")
        val many = measure("a\nb\nc\nd\ne\nf")

        assertTrue("the field grew", many.fieldBottom - many.fieldTop > one.fieldBottom - one.fieldTop + 40f)
        // Same distance from the field's bottom edge whatever the line count
        assertEquals(one.fieldBottom - one.sendBottom, many.fieldBottom - many.sendBottom, 1f)
        // And not centred: the button sits below the field's top half
        assertTrue("the button is at the bottom", many.sendTop > many.fieldTop + (many.fieldBottom - many.fieldTop) / 2)
    }
}
