package com.nyx.nyxchat.ui.gcall

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupCallTilesTest {

    @Test
    fun `a long name is shortened and what says it is another device stays whole`() {
        val name = "Aleksandra Konstantinovic Obradovic"
        val participant = GroupCallParticipant("pid", "did:peer:m", name, null, muted = true, camera = false, speaking = false, proven = true, otherDevice = true)
        val video: GroupCallVideo = mock()

        ComposeSemanticsHost {
            MyApplicationTheme {
                // The root has the screen's size whatever it asks for, so the tile's own width is set one level down
                Box { Box(Modifier.size(200.dp)) { ParticipantTile(TileModel(participant, shownName(participant)), video, showVideo = false) } }
            }
        }.use { host ->
            // Each text of the tile with the width it got and the width all of it needs
            val texts = host.unmergedNodes().mapNotNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") ?: return@mapNotNull null
                val layouts = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                Triple(text, node.boundsInRoot, layouts.single().multiParagraph.intrinsics.maxIntrinsicWidth)
            }
            val (_, suffix, suffixNeeds) = texts.single { "(on another device)" in it.first }
            assertTrue("what says it is another device is cut: $texts", suffix.width >= suffixNeeds.toInt() && suffix.right <= 200f)
            val (_, shown, nameNeeds) = texts.single { name in it.first }
            assertTrue("the name is shortened: $texts", shown.width < nameNeeds)
        }
    }
}
