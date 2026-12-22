package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.SearchableMessage
import com.nyx.nyxchat.domain.search.SearchText

/**
 * Matching for in-conversation search, kept apart from the ViewModel so the bubbles can highlight
 * with exactly the rule that found the message. The rule itself is [SearchText]'s.
 */
internal object ChatSearch {

    fun matches(text: String, query: String): Boolean = SearchText.matches(text, query)

    fun matchRanges(text: String, query: String): List<IntRange> = SearchText.matchRanges(text, query)

    /**
     * The ids of the messages whose text matches [query], newest first.
     *
     * System notices are not messages anyone wrote, and the encryption banner would match half of
     * the queries, so they are left out. A caption counts as text: it is stored in `content`.
     * Ties on the timestamp keep the screen's order, which is a stable sort read backwards.
     */
    fun findMatchingIds(messages: List<Message>, query: String): List<String> = findMatchingIdsIn(
        messages
            .filter { it.type != MessageType.SYSTEM }
            .map { SearchableMessage(it.id, it.content, it.timestamp) },
        query,
    )

    /**
     * The same rule over the stored text of a whole conversation, which is what a search reads so
     * that it reaches past the messages the screen holds. The caller leaves system notices out.
     */
    fun findMatchingIdsIn(messages: List<SearchableMessage>, query: String): List<String> {
        val matches = SearchText.matcherFor(query)
        return messages
            .filter { matches(it.content) }
            .sortedBy { it.timestamp }
            .asReversed()
            .map { it.id }
    }
}
