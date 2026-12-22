package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ChatFilter
import com.nyx.nyxchat.domain.model.SearchFilter
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The filter chips under the Chats header keep their whole label on one line at any width, the
 * selected chip (a glass button) and the others alike; a row too narrow for them scrolls sideways.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class FilterChipRowTest {

    @Test
    fun `should keep every search chip's label whole on one line in a row too narrow for them`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                Box(Modifier.width(NARROW)) {
                    FilterChipRow {
                        SearchFilterButton(SearchFilter.MESSAGES, isSelected = false, onClick = {})
                        SearchFilterButton(SearchFilter.GROUPS, isSelected = false, onClick = {})
                        SearchFilterButton(SearchFilter.PEOPLE, isSelected = true, onClick = {})
                    }
                }
            }
        }.use { host ->
            listOf("Messages", "Groups", "People").forEach { label -> assertWhole(host.unmergedNodeWithText(label), label) }
            host.assertScrolls("People")
        }
    }

    @Test
    fun `should keep every chat chip's label whole on one line in a row too narrow for them`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                Box(Modifier.width(NARROW)) {
                    FilterChipRow {
                        ChatFilter.values().forEachIndexed { index, filter ->
                            FilterButton(filter, isSelected = index == ChatFilter.values().lastIndex, onClick = {})
                        }
                    }
                }
            }
        }.use { host ->
            listOf("All", "Messages", "Groups").forEach { label -> assertWhole(host.unmergedNodeWithText(label), label) }
            host.assertScrolls("Groups")
        }
    }

    private fun assertWhole(node: SemanticsNode, label: String) {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
        val layout = results.single()

        // Measured with all the width it wants, which is what keeps it whole; a chip handed the
        // few pixels the chips before it left over would wrap or end in an ellipsis
        assertEquals("$label is measured with an unbounded width", Constraints.Infinity, layout.layoutInput.constraints.maxWidth)
        assertEquals("$label wraps", 1, layout.lineCount)
        assertFalse("$label is ellipsized", layout.isLineEllipsized(0))
        assertEquals("$label is drawn whole", label.length, layout.getLineEnd(0, visibleEnd = true))
    }

    private fun ComposeSemanticsHost.assertScrolls(label: String) {
        val right = unmergedNodeWithText(label).boundsInRoot.right
        assertTrue("$label lies past the row's end, so the row scrolls: $right", right > view.resources.displayMetrics.density * NARROW.value)
    }

    private companion object {
        /** Less than the three chips need side by side. */
        val NARROW = 100.dp
    }
}
