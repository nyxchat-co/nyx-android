package com.nyx.nyxchat.ui.gcall

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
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

        assertNameShortenedAndSuffixWhole(name) { ParticipantTile(TileModel(participant, shownName(participant)), video, showVideo = false) }
    }

    @Test
    fun `the caption of a shared screen is shortened the same way`() {
        val name = "Aleksandra Konstantinovic Obradovic"
        val sharer = GroupCallParticipant("pid", "did:peer:m", name, null, muted = false, camera = false, speaking = false, proven = true, otherDevice = true)
        val video: GroupCallVideo = mock { on { createScreenView(any(), any()) } doAnswer { View(it.getArgument(0)) } }

        assertNameShortenedAndSuffixWhole(name) { ScreenTile(sharer, video, Modifier.fillMaxSize()) }
    }

    @Test
    fun `in the strip a second device is named alone and read out in full`() {
        val participant = GroupCallParticipant("pid", "did:peer:m", "Ana", null, muted = false, camera = false, speaking = false, proven = true, otherDevice = true)
        val video: GroupCallVideo = mock()

        ComposeSemanticsHost {
            MyApplicationTheme { Box { ParticipantTile(TileModel(participant, shownName(participant)), video, showVideo = false, modifier = Modifier.size(96.dp), inStrip = true) } }
        }.use { host ->
            val nodes = host.unmergedNodes()
            val texts = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") }
            // The avatar draws the initial
            assertEquals(listOf("Ana"), texts.filter { it.length > 1 })
            assertEquals(listOf("Ana (on another device)"), nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("") })
        }
    }

    @Test
    fun `words about the device that do not fit even without the name end in an ellipsis`() {
        ComposeSemanticsHost {
            MyApplicationTheme { Box { Box(Modifier.size(60.dp)) { NameLine("Ana (on another device)", "Ana", MaterialTheme.typography.labelMedium) } } }
        }.use { host ->
            val suffix = host.unmergedNodes().single { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { "another" in it.text } == true }
            val layouts = mutableListOf<TextLayoutResult>()
            suffix.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            assertTrue(layouts.single().isLineEllipsized(0))
        }
    }

    /** Shows [content] 200 dp wide: the end that says it is another device is drawn whole, and [name] is what gave way. */
    private fun assertNameShortenedAndSuffixWhole(name: String, content: @Composable () -> Unit) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                // The root has the screen's size whatever it asks for, so the content's own width is set one level down
                Box { Box(Modifier.size(200.dp)) { content() } }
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
