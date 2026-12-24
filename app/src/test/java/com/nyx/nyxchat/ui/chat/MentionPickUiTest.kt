package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The mention list shows and finds a member by nickname, and the text that is sent gets the name the group knows. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class MentionPickUiTest {

    @Test
    fun `a pick from the list inserts the group name, not the nickname`() {
        val field = TextFieldState("Hi @Mu")
        val picked = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                MessageInputSection(
                    fieldState = field,
                    onImagesReceived = null,
                    onSendMessage = {},
                    onEditLast = {},
                    onScheduleClick = null,
                    canSendDraft = true,
                    characterLimit = null,
                    isOverLimit = false,
                    showTooLong = false,
                    onFooterHeightChange = {},
                    mentionCandidates = listOf(GroupMember("Ana", "did:key:zAna", nickname = "Mum")),
                    onMentionPicked = { _, name -> picked += name },
                )
            }
        }.use { host ->
            host.settle()
            val row = host.nodes().single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Mum" } }
            row.config[SemanticsActions.OnClick].action!!.invoke()
            host.settle()
        }

        assertEquals("Hi @Ana ", field.text.toString())
        assertEquals(listOf("Ana"), picked)
    }
}
