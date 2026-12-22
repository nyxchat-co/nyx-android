package com.nyx.nyxchat.ui.share

import com.nyx.nyxchat.TestNyxChatApplication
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
}
