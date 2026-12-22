package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.architecture.LayerSources
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.LocalGlassHaze
import com.nyx.nyxchat.ui.components.LocalModalHaze
import com.nyx.nyxchat.ui.components.ModalHazeHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The blur behind a chat's sheets next to the glass scene of its composer.
 *
 * Haze redraws its source only when an area is added, moved or restyled, or when the last
 * area goes. The composer's glass keeps an area on the scene's state for as long as the chat is
 * open, so a sheet that took the same state left its blur on screen after it closed: in a whistle
 * thread, a one-to-one chat and a group alike. The sheet's backdrop therefore has to be the only
 * area on a state of its own, which is what these tests pin. A state counts areas whether or not a
 * source exists, so the source nodes themselves are read from the sources.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatHazeSourcesTest {

    @Test
    fun `should leave the composer's blur area alone when a sheet opens, and count the sheet on the modal host`() {
        lateinit var composer: HazeState
        val modal = ModalHazeHost()
        var sheetOpen by mutableStateOf(false)
        ComposeSemanticsHost {
            MyApplicationTheme {
                CompositionLocalProvider(LocalModalHaze provides modal) {
                    GlassScene {
                        composer = checkNotNull(LocalGlassHaze.current).state
                        GlassBackdrop(Modifier.fillMaxSize()) {
                            Box(Modifier.align(Alignment.BottomCenter).size(40.dp).hazeEffect(composer))
                        }
                        if (sheetOpen) {
                            BottomSheetModal(title = "Menu", onDismiss = { sheetOpen = false }) {}
                        }
                    }
                }
            }
        }.use { host ->
            assertEquals("the composer's glass", 1, composer.areas.size)
            assertEquals("no sheet yet", 0, modal.openCount)

            sheetOpen = true
            host.settle()
            assertEquals("the sheet must not join the composer's state", 1, composer.areas.size)
            assertEquals("the sheet is counted for the root's blur", 1, modal.openCount)

            sheetOpen = false
            host.settle()
            assertEquals("the composer's glass stays", 1, composer.areas.size)
            assertEquals("the sheet is gone, so the root stops blurring", 0, modal.openCount)
        }
    }

    @Test
    fun `should make the message list a source of the modal state outside the composer's`() {
        val source = LayerSources.blankComments(LayerSources.file("ui/chat/ChatScreen.kt").readText())
            .replace(Regex("\\s+"), "")

        assertTrue(source.contains("GlassBackdrop(Modifier.fillMaxSize().hazeSource(state=modalHazeState))"))
    }
}
