package com.nyx.nyxchat.ui.chat.components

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

/** The notice that opens every conversation, as the list draws it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class EncryptionNoticeUiTest {

    @Test
    fun `should speak the notice alone, with no description of the lock before it`() {
        ComposeSemanticsHost {
            MyApplicationTheme { EncryptionNoticeItem() }
        }.use { host ->
            val spoken = host.nodes().mapNotNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
            }

            assertEquals(listOf(NOTICE), spoken)
        }
    }

    private companion object {
        const val NOTICE = "Messages are end-to-end encrypted. No one outside this chat, not even Nyx, can read them."
    }
}
