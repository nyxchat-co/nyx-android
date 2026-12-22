package com.nyx.nyxchat.ui.calls

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallsHeaderTest {

    @Test
    fun `should show the more button only when the log has an entry`() {
        var opened = 0
        ComposeSemanticsHost { MyApplicationTheme { HeaderSection(showMore = false, onMore = { opened++ }) } }.use { host ->
            assertFalse(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("More options") == true })
        }
        ComposeSemanticsHost { MyApplicationTheme { HeaderSection(showMore = true, onMore = { opened++ }) } }.use { host ->
            host.click(host.nodeWithContentDescription("More options"))
        }
        assertEquals(1, opened)
    }
}
