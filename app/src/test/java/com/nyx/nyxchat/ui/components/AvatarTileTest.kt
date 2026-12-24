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

/** Every avatar goes through [AvatarTile]: it keeps the size it is given and its content fills it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AvatarTileTest {

    @Test
    fun `the tile keeps its outer size and its content fills it`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                // The host's constraints are tight, so the tile is centred to be free to take its own size
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AvatarTile(size = 48.dp, cornerRadius = 15.dp, modifier = Modifier.testTag("tile")) {
                        Box(Modifier.fillMaxSize().testTag("inner"))
                    }
                }
            }
        }.use { host ->
            val tile = host.unmergedNodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == "tile" }
            val inner = host.unmergedNodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == "inner" }
            assertEquals(tile.size.width, tile.size.height)
            assertEquals("no ring: the content takes the whole tile", tile.size, inner.size)
        }
    }

    @Test
    fun `an avatar with no photo draws its initials in the tile`() {
        ComposeSemanticsHost {
            MyApplicationTheme { AvatarImage(name = "Ana Petrovic", seed = "chat-1") }
        }.use { host ->
            assertTrue(host.hasText("AP"))
        }
    }
}
