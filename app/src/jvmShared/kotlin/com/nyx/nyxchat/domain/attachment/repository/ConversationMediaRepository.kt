package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.ConversationMediaItem
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaPage
import com.nyx.nyxchat.domain.attachment.model.LinkMessage
import kotlinx.coroutines.flow.Flow

/**
 * What the media screen of one conversation lists (Media, Links, Files), newest message first and
 * a window of [limit] rows at a time, read by the conversation's id alone. A message deleted for
 * everyone, a view-once one and one whose time ran out at `now` are never in it. Each Flow emits
 * again when the conversation's messages or items change, and ends without a failure when the
 * session locks.
 */
interface ConversationMediaRepository {
    /** The newest [limit] pictures and videos of [conversationId], each message's items in item order. */
    fun observeMedia(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<ConversationMediaItem>>

    /** The newest [limit] files of [conversationId]: everything that is not a picture, a video or a voice note. */
    fun observeFiles(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<ConversationMediaItem>>

    /** The newest [limit] messages of [conversationId] whose text may hold a link; the links are read out of them by the caller. */
    fun observeLinkMessages(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<LinkMessage>>
}
