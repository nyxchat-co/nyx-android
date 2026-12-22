package com.nyx.nyxchat.ui.storage

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every option of a choice sheet is its own radio button a screen reader can reach and select. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChoiceSheetSemanticsTest {

    @Test
    fun `each option is a separate radio button and only the chosen one is selected`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChoiceOptions(
                    choices = listOf(Choice(1, "Standard"), Choice(2, "HD")),
                    selected = 2,
                    onSelect = {},
                )
            }
        }.use { host ->
            val standard = host.nodeWithText("Standard")
            val hd = host.nodeWithText("HD")

            assertEquals(Role.RadioButton, standard.config.getOrNull(SemanticsProperties.Role))
            assertEquals(Role.RadioButton, hd.config.getOrNull(SemanticsProperties.Role))
            assertEquals(false, standard.config.getOrNull(SemanticsProperties.Selected))
            assertEquals(true, hd.config.getOrNull(SemanticsProperties.Selected))
        }
    }
}
