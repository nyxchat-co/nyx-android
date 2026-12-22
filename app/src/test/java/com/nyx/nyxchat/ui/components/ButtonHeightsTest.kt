package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The visible fill of the primary pill, the disabled one and the grey button of one [ButtonSize] is
 * the same height. Each is read from its button node, whose bounds sit inside the ring.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class ButtonHeightsTest {

    @Test
    fun `should draw the primary, disabled and grey fills of a size equally tall`() {
        listOf(ButtonSize.Large, ButtonSize.Medium, ButtonSize.Small).forEach { size ->
            ComposeSemanticsHost {
                MyApplicationTheme {
                    Column {
                        GlassButton(text = "Primary", onClick = {}, size = size, icon = null)
                        GlassButton(text = "Disabled", onClick = {}, size = size, icon = null, enabled = false)
                        FlatButton(text = "Grey", onClick = {}, size = size)
                    }
                }
            }.use { host ->
                val heights = host.nodes()
                    .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
                    .map { it.size.height }
                assertEquals("${size.name} $heights", 3, heights.size)
                assertEquals("${size.name} $heights", 1, heights.toSet().size)
            }
        }
    }
}
