package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PendingConnectionState
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the scanner sees of a connection the other person has not accepted: a chip on its row in the
 * chat list, and a banner in its chat, each saying waiting or expired.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PendingConnectionUiTest {

    private fun direct(status: ConversationStatus, createdAt: Long) = Conversation(
        id = "direct-1",
        name = null,
        participants = listOf(
            Participant("did:peer:2.me", "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
            Participant("did:peer:2.sara", "Sara", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = createdAt,
        updatedAt = createdAt,
        type = ConversationType.DIRECT,
        status = status,
        avatarUrl = null,
    )

    @Test
    fun `should mark a connection still waiting for the accept in the chat list`() {
        ComposeSemanticsHost {
            MyApplicationTheme { ChatItem(conversation = direct(ConversationStatus.PENDING, System.currentTimeMillis()), onClick = {}) }
        }.use { host ->
            assertTrue(host.hasText("Waiting"))
            assertFalse(host.hasText("Expired"))
        }
    }

    @Test
    fun `should mark a connection whose invitation expired in the chat list`() {
        ComposeSemanticsHost {
            MyApplicationTheme { ChatItem(conversation = direct(ConversationStatus.PENDING, createdAt = 0L), onClick = {}) }
        }.use { host ->
            assertTrue(host.hasText("Expired"))
        }
    }

    @Test
    fun `should mark an accepted connection with no chip`() {
        ComposeSemanticsHost {
            MyApplicationTheme { ChatItem(conversation = direct(ConversationStatus.ACTIVE, System.currentTimeMillis()), onClick = {}) }
        }.use { host ->
            assertFalse(host.hasText("Waiting"))
            assertFalse(host.hasText("Expired"))
        }
    }

    @Test
    fun `should explain the disabled composer of a waiting and of an expired connection`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatStatusBanner(isWhistlePending = false, isWhistleClosed = false, isGroupLeft = false, pendingConnection = PendingConnectionState.WAITING)
            }
        }.use { host ->
            assertTrue(host.hasText("Waiting for them to accept your invitation. You can write once they do."))
        }
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatStatusBanner(isWhistlePending = false, isWhistleClosed = false, isGroupLeft = false, pendingConnection = PendingConnectionState.EXPIRED)
            }
        }.use { host ->
            assertTrue(host.hasText("Your invitation expired before they accepted it. Scan their code again to connect."))
        }
    }
}
