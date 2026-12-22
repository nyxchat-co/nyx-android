package com.nyx.nyxchat.ui.appearance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The three cards of the palette choice, as a screen reader and a tap meet them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ThemeChoiceCardsUiTest {

    @Test
    fun `offers Dark, Light and System as radio buttons with the chosen one selected`() {
        ThemeMode.entries.forEach { chosen ->
            ComposeSemanticsHost {
                MyApplicationTheme { ThemeChoiceCards(selected = chosen, onSelect = {}) }
            }.use { host ->
                val cards = LABELS.mapValues { (_, label) -> host.nodeWithText(label) }

                assertEquals(ThemeMode.entries.toSet(), cards.keys)
                cards.forEach { (mode, node) ->
                    assertEquals("$mode radio button", Role.RadioButton, node.config.getOrNull(SemanticsProperties.Role))
                    assertEquals("$mode selected while $chosen is chosen", mode == chosen, node.config.getOrNull(SemanticsProperties.Selected))
                }
            }
        }
    }

    @Test
    fun `a tap on a card chooses exactly that mode, once`() {
        ThemeMode.entries.forEach { target ->
            val chosen = mutableListOf<ThemeMode>()
            ComposeSemanticsHost {
                MyApplicationTheme { ThemeChoiceCards(selected = ThemeMode.DARK, onSelect = { chosen += it }) }
            }.use { host ->
                host.click(host.nodeWithText(LABELS.getValue(target)))

                assertEquals(listOf(target), chosen)
            }
        }
    }

    @Test
    fun `the selection follows the state it is given`() {
        var selected by mutableStateOf(ThemeMode.DARK)
        ComposeSemanticsHost {
            MyApplicationTheme { ThemeChoiceCards(selected = selected, onSelect = {}) }
        }.use { host ->
            assertEquals(true, host.nodeWithText("Dark").config.getOrNull(SemanticsProperties.Selected))

            selected = ThemeMode.SYSTEM
            host.settle()

            assertEquals(false, host.nodeWithText("Dark").config.getOrNull(SemanticsProperties.Selected))
            assertEquals(true, host.nodeWithText("System").config.getOrNull(SemanticsProperties.Selected))
        }
    }

    private companion object {
        val LABELS = mapOf(ThemeMode.DARK to "Dark", ThemeMode.LIGHT to "Light", ThemeMode.SYSTEM to "System")
    }
}
