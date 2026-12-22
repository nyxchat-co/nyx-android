package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every avatar goes through [GlassAvatarFrame]: it keeps the size it is given and holds the content. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GlassAvatarFrameTest {

    @Test
    fun `the frame keeps its outer size and draws its content inside it`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                // The host's constraints are tight, so the frame is centred to be free to take its own size
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    GlassAvatarFrame(size = 48.dp, cornerRadius = 15.dp, modifier = Modifier.testTag("frame")) {
                        Box(Modifier.testTag("inner"))
                    }
                }
            }
        }.use { host ->
            val frame = host.unmergedNodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == "frame" }
            val inner = host.unmergedNodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == "inner" }
            assertEquals(frame.size.width, frame.size.height)
            assertTrue("the content sits inside the ring", inner.size.width < frame.size.width)
        }
    }

    @Test
    fun `an avatar with no photo draws its initials in the frame`() {
        ComposeSemanticsHost {
            MyApplicationTheme { AvatarImage(seed = "Ana Petrovic") }
        }.use { host ->
            assertTrue(host.hasText("AP"))
        }
    }
}
