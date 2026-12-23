package com.nyx.nyxchat.ui.settings.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * How Settings lays out its rows: every row sets its paragraph a token's width below its label.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SettingsLayoutTest {

    @Test
    fun `should set the paragraph of a row below its label by the spacing token`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SettingsRow(label = "Change PIN", supportingText = "Replace the PIN that unlocks Nyx", onClick = {}, onClickLabel = "Change PIN")
            }
        }.use { host ->
            val label = host.unmergedNodeWithText("Change PIN")
            val paragraph = host.unmergedNodeWithText("Replace the PIN that unlocks Nyx")

            assertTrue(
                "gap ${paragraph.boundsInRoot.top - label.boundsInRoot.bottom} under ${host.density * Dimensions.textGapTight.value}",
                paragraph.boundsInRoot.top - label.boundsInRoot.bottom >= host.density * Dimensions.textGapTight.value - ONE_PIXEL,
            )
        }
    }

    @Test
    fun `should set the paragraph of a toggle row below its label by the same token`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SettingsToggleRow(
                    label = "Link previews",
                    checked = true,
                    onCheckedChange = {},
                    onToggleLabel = "Toggle",
                    toggleStateDescription = "On",
                    supportingText = "Fetch a preview of the first link in a message",
                )
            }
        }.use { host ->
            val label = host.unmergedNodeWithText("Link previews")
            val paragraph = host.unmergedNodeWithText("Fetch a preview of the first link in a message")

            assertTrue(paragraph.boundsInRoot.top - label.boundsInRoot.bottom >= host.density * Dimensions.textGapTight.value - ONE_PIXEL)
        }
    }

    private val ComposeSemanticsHost.density: Float
        get() = view.resources.displayMetrics.density

    private companion object {
        const val ONE_PIXEL = 1.5f
    }
}
