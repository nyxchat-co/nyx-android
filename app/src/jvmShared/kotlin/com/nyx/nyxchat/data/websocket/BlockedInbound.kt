package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether a message the pipeline has already unpacked, and whose ratchet step is stored, comes
 * from a contact we blocked. [InboundPipeline] asks before it runs the handlers and settles the
 * message as done without them, so a blocked contact's content leaves no row, no notification and
 * no unread count, while the session keeps advancing and unblocking needs no new keys.
 *
 * The session's own messages ([KEPT_TYPES]) still reach their handlers, and so does a `chat-delete`,
 * which closes a blocked chat instead of deleting it.
 */
@Singleton
class BlockedInbound @Inject constructor(
    private val conversations: dagger.Lazy<ConversationDao>,
) {
    suspend fun drops(handlerJson: String): Boolean {
        val message = JSONObject(handlerJson)
        if (message.optString("type") in KEPT_TYPES) return false
        val from = message.optString("from")
        return conversations.get().findDirectConversationCandidates(from).any {
            it.blocked && ConversationMapper.hasParticipant(it, from)
        }
    }

    companion object {
        val KEPT_TYPES = RatchetWire.BARE_TYPES + RatchetWire.TYPE_HELLO + ChatDeleteCodec.TYPE_CHAT_DELETE
    }
}
