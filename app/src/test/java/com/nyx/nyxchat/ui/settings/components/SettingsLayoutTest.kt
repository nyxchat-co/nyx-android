package com.nyx.nyxchat.ui.settings.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * How Settings lays out its rows: the display-name editor keeps its two controls together at the
 * end of the row with the field taking the rest, and every row sets its paragraph a token's width
 * below its label.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SettingsLayoutTest {

    @Test
    fun `should put cancel and confirm side by side at the end, with the field taking the rest`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                editingCard()
            }
        }.use { host ->
            val cancel = host.nodeWithContentDescription("Cancel")
            val save = host.nodeWithContentDescription("Save")
            val field = host.nodes().single { it.config.getOrNull(SemanticsProperties.EditableText) != null }

            val density = host.density
            // An IconButton draws 40dp inside its 48dp touch target, so touching targets leave 8dp
            // between the drawn buttons; a row gap would add to that
            assertNear("confirm follows cancel, their touch targets touching", cancel.boundsInRoot.right + TOUCH_INSET * density * 2, save.boundsInRoot.left)
            assertNear(
                "the controls end the row",
                host.view.width - density * Dimensions.settingsRowHorizontalPadding.value - density * TOUCH_INSET,
                save.boundsInRoot.right,
            )
            // The field's text node sits inside the field's own horizontal padding
            assertNear(
                "the field takes what the controls leave",
                cancel.boundsInRoot.left - density * TOUCH_INSET,
                field.boundsInRoot.right + density * Dimensions.paddingMedium.value,
            )
        }
    }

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

    @Composable
    private fun editingCard() {
        ProfileCard(
            displayName = "Alice",
            avatarUrl = null,
            avatar = null,
            isEditing = true,
            draft = "Alice",
            isSaving = false,
            avatarContentDescription = "Your avatar",
            displayNameLabel = "Display name",
            placeholder = "Your name",
            editActionLabel = "Edit",
            saveActionLabel = "Save",
            cancelActionLabel = "Cancel",
            onEditClick = {},
            onDraftChange = {},
            onSave = {},
            onCancel = {},
        )
    }

    private fun assertNear(message: String, expected: Float, actual: Float) {
        assertTrue("$message: $expected vs $actual", abs(expected - actual) <= ONE_PIXEL)
    }

    private val ComposeSemanticsHost.density: Float
        get() = view.resources.displayMetrics.density

    private companion object {
        const val ONE_PIXEL = 1.5f
        const val TOUCH_INSET = 4f
    }
}
