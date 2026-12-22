package com.nyx.nyxchat.ui.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.selection.selectionConversation
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatItemDraftTest {

    @Test
    fun `a row with a draft is read as Draft followed by its text`() {
        val conversation = selectionConversation("a").copy(draftText = "see you at 6")
        ComposeSemanticsHost {
            MyApplicationTheme { ChatItem(conversation = conversation, onClick = {}) }
        }.use { host ->
            assertTrue(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Draft: see you at 6") == true })
        }
    }
}
