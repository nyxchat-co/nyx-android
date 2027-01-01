package com.nyx.nyxchat.ui.settings

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.children
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class RemoveDeviceModalTest {

    @Test
    fun `the dialog says when to choose lost or stolen at Maximum and for a device with no closing`() {
        val choice = RuntimeEnvironment.getApplication().getString(R.string.linked_devices_lost_when)
        // Case, at Maximum, a device with no closing, a device that never answered, whether the choice is said
        val cases = listOf(
            Removal("below Maximum", maximum = false, cannotBeCut = false, pending = false, said = false),
            Removal("at Maximum", maximum = true, cannotBeCut = false, pending = false, said = true),
            Removal("no closing", maximum = false, cannotBeCut = true, pending = false, said = true),
            Removal("never answered", maximum = true, cannotBeCut = true, pending = true, said = false),
        )
        for (case in cases) {
            val row = LinkedDeviceRow("d1", "Laptop", "linux", pending = case.pending, cannotBeCut = case.cannotBeCut)
            ComposeSemanticsHost { MyApplicationTheme { RemoveDeviceModal(row, case.maximum, onRemove = {}, onLost = {}, onCancel = {}) } }.use { _ ->
                assertEquals(case.name, case.said, dialogTexts().any { choice in it })
                ShadowDialog.getLatestDialog().dismiss()
            }
        }
    }

    private data class Removal(val name: String, val maximum: Boolean, val cannotBeCut: Boolean, val pending: Boolean, val said: Boolean)

    /** The texts of the dialog, which is a window of its own. */
    private fun dialogTexts(): List<String> {
        fun root(view: View): ViewRootForTest? = view as? ViewRootForTest ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::root)
        val top = checkNotNull(root(checkNotNull(ShadowDialog.getLatestDialog().window).decorView)).semanticsOwner.unmergedRootSemanticsNode
        fun texts(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::texts)
        return texts(top)
    }
}
