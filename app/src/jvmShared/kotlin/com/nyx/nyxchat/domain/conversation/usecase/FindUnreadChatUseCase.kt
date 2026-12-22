package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Which chat the generic "New message" leads to, from the unread counts alone. */
internal object UnreadChatPick {
    sealed interface Pick {
        /** Nothing unread yet: the message may still be on its way. */
        data object None : Pick

        data class One(val id: String) : Pick

        /** Several chats are unread: the list is the right place. */
        data object Several : Pick
    }

    /** Only visible, live, unmuted direct chats and groups count: those are the ones that can notify. */
    fun of(rows: List<Conversation>, now: Long): Pick {
        val unread = rows.filter {
            it.unreadCount > 0 &&
                !it.isHidden &&
                !it.isMutedAt(now) &&
                it.status == ConversationStatus.ACTIVE &&
                (it.type == ConversationType.DIRECT || it.type == ConversationType.GROUP)
        }
        return when (unread.size) {
            0 -> Pick.None
            1 -> Pick.One(unread.single().id)
            else -> Pick.Several
        }
    }
}

/**
 * The chat the generic "New message" is about, which names none: the one visible chat with an
 * unread message, once it has arrived. Null when several chats are unread, none shows up in time, or the app locks meanwhile.
 */
class FindUnreadChatUseCase @Inject constructor(
    private val messages: MessageRepository,
) {
    suspend operator fun invoke(): String? = withTimeoutOrNull(WAIT_MS) {
        messages.getConversations()
            .map { UnreadChatPick.of(it, System.currentTimeMillis()) }
            .firstOrNull { it != UnreadChatPick.Pick.None }
    }.let { (it as? UnreadChatPick.Pick.One)?.id }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
