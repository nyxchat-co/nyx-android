package com.nyx.nyxchat.ui.share

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.share.usecase.ShareTargets
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The "Share to" list: a row per conversation, the whistles under their heading, and the empty states. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ShareTargetContentUiTest {

    private fun conversation(id: String, name: String, type: ConversationType = ConversationType.GROUP) = Conversation(
        id = id,
        name = name,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    @Test
    fun `should hand the tapped conversation to the caller`() {
        val tapped = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                ShareTargetContent(
                    state = ShareTargetUiState(isLoading = false, targets = ShareTargets(listOf(conversation("a", "Family"), conversation("b", "Work")), emptyList())),
                    onQueryChange = {},
                    onTargetClick = { tapped += it },
                    onCancel = {},
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Share to"))
            assertFalse("no whistles, no heading", host.hasText("Whistles"))

            host.click(host.nodeWithText("Work"))

            assertEquals(listOf("b"), tapped)
        }
    }

    @Test
    fun `should list whistles under their own heading`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ShareTargetContent(
                    state = ShareTargetUiState(
                        isLoading = false,
                        targets = ShareTargets(listOf(conversation("a", "Family")), listOf(conversation("w", "Daily Post", ConversationType.WHISTLE))),
                    ),
                    onQueryChange = {},
                    onTargetClick = {},
                    onCancel = {},
                )
            }
        }.use { host ->
            assertTrue(host.nodeWithText("Family").boundsInRoot.top < host.nodeWithText("Whistles").boundsInRoot.top)
            assertTrue(host.nodeWithText("Whistles").boundsInRoot.top < host.nodeWithText("Daily Post").boundsInRoot.top)
        }
    }

    @Test
    fun `should say so when no conversation can take a share`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ShareTargetContent(state = ShareTargetUiState(isLoading = false), onQueryChange = {}, onTargetClick = {}, onCancel = {})
            }
        }.use { host ->
            assertTrue(host.hasText("No conversations to share to"))
        }
    }

    @Test
    fun `should say so when the search finds nothing`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ShareTargetContent(state = ShareTargetUiState(isLoading = false, query = "zzz"), onQueryChange = {}, onTargetClick = {}, onCancel = {})
            }
        }.use { host ->
            assertTrue(host.hasText("No results found"))
            assertFalse(host.hasText("No conversations to share to"))
        }
    }

    // Tall enough for the whistle row to stay above the bar under the list
    @Test
    @Config(application = TestNyxChatApplication::class, qualifiers = "h1000dp")
    fun `should pick by a long press or the screen reader's Select, and keep a whistle out of a selection`() {
        val tapped = mutableListOf<String>()
        val picked = mutableListOf<String>()
        val targets = ShareTargets(listOf(conversation("a", "Family"), conversation("b", "Work")), listOf(conversation("w", "Daily Post", ConversationType.WHISTLE)))
        ComposeSemanticsHost {
            MyApplicationTheme {
                ShareTargetContent(
                    state = ShareTargetUiState(isLoading = false, targets = targets, selectedIds = setOf("a")),
                    onQueryChange = {},
                    onTargetClick = { tapped += it },
                    onCancel = {},
                    onTargetSelect = { picked += it },
                )
            }
        }.use { host ->
            assertTrue("one picked chat is opened", host.hasText("Open chat"))

            host.longClick(host.nodeWithText("Work"))
            host.nodeWithText("Work").config[SemanticsActions.CustomActions].single { it.label == "Select" }.action()
            val whistle = host.nodeWithText("Daily Post")
            host.click(whistle)
            host.longClick(whistle)

            assertEquals(listOf("b", "b"), picked)
            assertEquals(emptyList<String>(), tapped)
            assertTrue("dimmed for a screen reader too", SemanticsProperties.Disabled in whistle.config)
        }
    }

    @Test
    fun `should not tell a screen reader that an eleventh chat was picked`() {
        val picked = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                ShareTargetContent(
                    state = ShareTargetUiState(isLoading = false, targets = ShareTargets(listOf(conversation("a", "Family")), emptyList()), selectedIds = (1..ForwardRules.MAX_TARGETS).map { "c$it" }.toSet()),
                    onQueryChange = {},
                    onTargetClick = {},
                    onCancel = {},
                    onTargetSelect = { picked += it },
                )
            }
        }.use { host ->
            assertFalse(host.nodeWithText("Family").config[SemanticsActions.CustomActions].single { it.label == "Select" }.action())

            assertEquals(emptyList<String>(), picked)
        }
    }
}
