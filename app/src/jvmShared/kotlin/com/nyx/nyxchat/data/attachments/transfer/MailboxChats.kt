package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.whistle.MailboxDids
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which chats are on a mailbox of the maximum anonymity mode (`docs/protocols/mailboxes.md`), told by our own DID of the
 * conversation on this device and by nothing else: on a linked device the one it speaks as under the DID the chat names
 * ([DeviceReceiveDids.speakingAs]). A chat whose move to a mailbox is still pending has its old DID until the peer
 * confirms the rebind, so it stays what it was until then. The blobs of a mailbox chat go the way a whistle thread's do
 * ([TransferLane.WHISTLE], [WhistleBlobLanes]): on the mailbox's own link and isolation key, never on the main account's.
 */
fun interface MailboxChats {
    /** The mailbox DID that is our own in [conversationId], a direct chat or a group, or null for a chat that is not on a mailbox. */
    suspend fun mailboxDidOf(conversationId: String): String?

    /** Whether the own DID of [conversationId] is a mailbox DID. */
    suspend fun isMailboxChat(conversationId: String): Boolean = mailboxDidOf(conversationId) != null
}

/** No mailboxes: the transfer layer of a test that has none. */
internal object NoMailboxChats : MailboxChats {
    override suspend fun mailboxDidOf(conversationId: String): String? = null
}

@Singleton
class RoomMailboxChats @Inject constructor(
    private val conversations: ConversationDao,
    private val mailboxDids: MailboxDids,
    private val ownDids: DeviceReceiveDids,
) : MailboxChats {
    override suspend fun mailboxDidOf(conversationId: String): String? {
        val entity = conversations.getConversationById(conversationId) ?: return null
        if (entity.type != ConversationType.DIRECT.name && entity.type != ConversationType.GROUP.name) return null
        return ownMailboxOf(entity.participants, ownDids, mailboxDids)
    }
}

/** The mailbox this device speaks from in the chat whose stored participants are [participants], or null when it speaks from none. */
internal suspend fun ownMailboxOf(participants: String, ownDids: DeviceReceiveDids, mailboxDids: MailboxDids): String? = ownDids
    .speakingAs(ConversationMapper.currentUserIds(participants).filter { it.isNotBlank() })
    .firstOrNull { mailboxDids.isMailbox(it) }
