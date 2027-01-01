package com.nyx.nyxchat.domain.share.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.search.SearchText
import javax.inject.Inject

/**
 * The conversations "Share to" offers, split the way the app keeps them apart.
 *
 * @property chats direct chats and groups
 * @property whistles whistle threads, listed under a heading of their own: the Chats tab never
 *   mixes them in, and a source who shares into one gets the whistle warnings in the chat
 * @property note the note to self, listed first: the stored conversation, or the stand-in
 *   ([Conversation.noteToSelf]) while it does not exist yet; null when the search does not match it
 */
data class ShareTargets(
    val chats: List<Conversation>,
    val whistles: List<Conversation>,
    val note: Conversation? = null,
) {
    val isEmpty: Boolean
        get() = note == null && chats.isEmpty() && whistles.isEmpty()
}

/**
 * Keeps the conversations that can take a share right now: ACTIVE ones only. A pending invitation,
 * a closed whistle and a group we left take nothing new, nor does a chat a linked device cannot write in yet (`notReady`), and an
 * archived chat is not offered. The note to self is always offered, first,
 * as the chat list pins it: the stored row, or the stand-in before the first open creates it. Its
 * row has no name of its own, so a search matches it by the localized title the caller passes as
 * `noteTitle`. What a particular peer receives (a whistle's record) is checked by
 * the chat when the items enter its composer, as for any pick.
 */
class FilterShareTargetsUseCase @Inject constructor() {

    operator fun invoke(conversations: List<Conversation>, query: String = "", noteTitle: String = "", notReady: Set<String> = emptySet()): ShareTargets {
        val needle = query.trim().take(MAX_QUERY_LENGTH)
        val matches = SearchText.matcherFor(needle)
        val note = (conversations.firstOrNull { it.isNoteToSelf } ?: Conversation.noteToSelf())
            .takeIf { needle.isEmpty() || matches(noteTitle) }
        val offered = conversations
            .filter { it.status == ConversationStatus.ACTIVE && !it.isNoteToSelf && !it.blocked && !it.isArchived && it.id !in notReady }
            .filter { needle.isEmpty() || matches(it.displayName) }
            .sortedWith(compareByDescending<Conversation> { it.isPinned }.thenByDescending { it.lastActivityAt })
        return ShareTargets(
            chats = offered.filter { it.type != ConversationType.WHISTLE },
            whistles = offered.filter { it.type == ConversationType.WHISTLE },
            note = note,
        )
    }

    private companion object {
        const val MAX_QUERY_LENGTH = 100
    }
}
