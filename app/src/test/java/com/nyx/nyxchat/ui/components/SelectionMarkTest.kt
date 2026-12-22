package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.stateDescription
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SelectionMarkTest {

    private fun choice(selected: Boolean, block: (ComposeSemanticsHost) -> Unit) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                Row(
                    modifier = Modifier
                        .selectable(selected = selected, role = Role.RadioButton, onClick = {})
                        .semantics { stateDescription = if (selected) "Selected" else "Not selected" },
                ) {
                    Text("Choice")
                    SelectionMark(selected = selected)
                }
            }
        }.use(block)
    }

    @Test
    fun `should leave the announcing to the row, selected or not`() {
        listOf(true to "Selected", false to "Not selected").forEach { (selected, spoken) ->
            choice(selected) { host ->
                val row = host.nodeWithText("Choice")

                assertEquals(spoken, row.stateDescription)
                assertTrue(host.unmergedNodes().none { it.config.contains(SemanticsProperties.ContentDescription) })
            }
        }
    }

    @Test
    fun `should take the same room whether selected or not`() {
        val sizes = listOf(true, false).map { selected ->
            var size = IntSize.Zero
            choice(selected) { host -> size = host.nodeWithText("Choice").size }
            size
        }

        assertEquals(sizes[0], sizes[1])
    }
}
