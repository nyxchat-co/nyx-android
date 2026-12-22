package com.nyx.nyxchat.ui.settings.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The rows of the media quality sheet (`docs/protocols/attachments.md`, "On the device"): Standard and HD as one radio group, the current one marked. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MediaQualityOptionsTest {

    @Test
    fun `should list standard and HD, marking the one that is selected`() {
        ComposeSemanticsHost {
            MyApplicationTheme { MediaQualityOptions(selected = MediaQuality.HD, onSelect = {}) }
        }.use { host ->
            val standard = host.nodeWithText("Standard")
            val hd = host.nodeWithText("HD")

            assertEquals("Not selected", standard.config.getOrNull(SemanticsProperties.StateDescription))
            assertEquals("Selected", hd.config.getOrNull(SemanticsProperties.StateDescription))
        }
    }

    @Test
    fun `should hand back the level that was tapped`() {
        val picked = mutableListOf<MediaQuality>()
        ComposeSemanticsHost {
            MyApplicationTheme { MediaQualityOptions(selected = MediaQuality.STANDARD, onSelect = { picked += it }) }
        }.use { host ->
            host.click(host.nodeWithText("HD"))
            host.click(host.nodeWithText("Standard"))

            assertEquals(listOf(MediaQuality.HD, MediaQuality.STANDARD), picked)
        }
    }
}
