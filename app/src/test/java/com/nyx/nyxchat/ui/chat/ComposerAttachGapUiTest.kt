package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.LayoutDirection
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The "+" of the composer stands as far from the text as from the edge of its field, whichever way the language reads. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class ComposerAttachGapUiTest {

    private class Bounds(val field: Rect, val attach: Rect?)

    private fun measure(attach: Boolean, direction: LayoutDirection): Bounds = ComposeSemanticsHost {
        MyApplicationTheme {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                MessageInputSection(
                    fieldState = TextFieldState("hello"),
                    onImagesReceived = null,
                    onSendMessage = {},
                    onEditLast = {},
                    onScheduleClick = null,
                    canSendDraft = true,
                    characterLimit = null,
                    isOverLimit = false,
                    showTooLong = false,
                    onFooterHeightChange = {},
                    attachAvailability = if (attach) AttachmentSendAvailability.Available else AttachmentSendAvailability.Hidden,
                )
            }
        }
    }.use { host ->
        host.settle()
        val label = RuntimeEnvironment.getApplication().getString(R.string.content_desc_attach)
        val nodes = host.nodes()
        Bounds(
            field = nodes.first { it.config.getOrNull(SemanticsProperties.EditableText) != null }.boundsInRoot,
            attach = nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }?.boundsInRoot,
        )
    }

    @Test
    fun `the plus stands as far from the text as from the edge of the field, left to right and right to left`() {
        for (direction in LayoutDirection.entries) {
            val ltr = direction == LayoutDirection.Ltr
            // Without the control the text starts 16dp in from the edge of its field
            val bare = measure(attach = false, direction)
            val edge = if (ltr) bare.field.left - 16 else bare.field.right + 16
            val shown = measure(attach = true, direction)
            // The 24dp glyph is centred in its 48dp target
            val glyph = shown.attach!!.deflate(12f)

            assertEquals("$direction, to the edge", 14f, if (ltr) glyph.left - edge else edge - glyph.right, 0.5f)
            assertEquals("$direction, to the text", 14f, if (ltr) shown.field.left - glyph.right else glyph.left - shown.field.right, 0.5f)
        }
    }
}
