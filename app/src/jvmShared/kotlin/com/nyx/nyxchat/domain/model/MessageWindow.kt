package com.nyx.nyxchat.domain.model

/**
 * The newest messages of a conversation, oldest first, as far as the window reaches.
 *
 * @property hasOlder true while the conversation holds messages older than the first one here
 */
data class MessageWindow(
    val messages: List<Message>,
    val hasOlder: Boolean,
)

/** What a search reads of a message: its id, its text (the caption of an attachment) and when it was sent. */
data class SearchableMessage(
    val id: String,
    val content: String,
    val timestamp: Long,
)
