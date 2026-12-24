package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.search.SearchText

/**
 * Represents a message that matched a search query.
 * Used to display search results with context like WhatsApp/Viber.
 */
data class MessageSearchResult(
    val messageId: String,
    val conversationId: String,
    val conversationName: String,
    val conversationAvatarUrl: String?,
    /** The picture the chat list draws for the conversation. */
    val conversationAvatar: AvatarRef? = null,
    val conversationType: ConversationType,
    val senderName: String,
    val senderId: String,
    val messageContent: String,
    val timestamp: Long,
    val isFromCurrentUser: Boolean,
) {
    /**
     * Creates a snippet of the message content with the matching text highlighted.
     * Returns a portion of the message centered around the match.
     *
     * @param query The search query to find in the message
     * @param maxLength Maximum length of the snippet (default 60 chars)
     * @return Pair of (before match, match, after match) for highlighting
     */
    fun getMatchSnippet(query: String, maxLength: Int = 60): MatchSnippet {
        val match = SearchText.matchRanges(messageContent, query).firstOrNull()

        if (match == null) {
            // No match found, return truncated content
            val truncated = if (messageContent.length > maxLength) {
                messageContent.take(maxLength - 3) + "..."
            } else {
                messageContent
            }
            return MatchSnippet(truncated, "", "")
        }

        val matchIndex = match.first
        val matchEnd = match.last + 1
        val matchLength = matchEnd - matchIndex

        // Calculate snippet window centered around the match
        var snippetStart = maxOf(0, matchIndex - (maxLength - matchLength) / 2)
        // A window never cuts an emoji in two, and always holds the whole match
        if (snippetStart > 0 && messageContent[snippetStart].isLowSurrogate()) snippetStart++
        var snippetEnd = minOf(messageContent.length, maxOf(snippetStart + maxLength, matchEnd))
        if (snippetEnd < messageContent.length && messageContent[snippetEnd].isLowSurrogate()) snippetEnd++

        val beforeMatch = if (snippetStart > 0) "..." else ""
        val afterMatch = if (snippetEnd < messageContent.length) "..." else ""

        val beforeText = beforeMatch + messageContent.substring(snippetStart, matchIndex)
        val matchText = messageContent.substring(matchIndex, matchEnd)
        val afterText = messageContent.substring(matchEnd, snippetEnd) + afterMatch

        return MatchSnippet(beforeText, matchText, afterText)
    }

    val isGroupMessage: Boolean
        get() = conversationType == ConversationType.GROUP
}

/**
 * Represents a snippet with the matching portion separated for highlighting.
 */
data class MatchSnippet(
    val beforeMatch: String,
    val matchText: String,
    val afterMatch: String,
) {
    val hasMatch: Boolean
        get() = matchText.isNotEmpty()
}
