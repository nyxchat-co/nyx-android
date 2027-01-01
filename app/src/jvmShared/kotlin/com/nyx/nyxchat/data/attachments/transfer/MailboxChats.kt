package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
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

    /**
     * Whether [conversationId] is one a linked device at Maximum has no working DID in yet: none at all, or one that is no mailbox
     * and that the main device's list does not name. Until it has one no account may ask for its blobs.
     */
    suspend fun awaitsMailbox(conversationId: String): Boolean = false

    /** Whether the blobs of [conversationId] stay off the main account: its own DID is a mailbox DID, or it waits for one. */
    suspend fun isMailboxChat(conversationId: String): Boolean = mailboxDidOf(conversationId) != null || awaitsMailbox(conversationId)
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
    private val mode: MaxAnonymityMode,
    private val devices: PeerDevices,
) : MailboxChats {
    override suspend fun mailboxDidOf(conversationId: String): String? = chat(conversationId)?.let { ownMailboxOf(it.participants, ownDids, mailboxDids) }

    override suspend fun awaitsMailbox(conversationId: String): Boolean {
        if (!mode.isOn()) return false
        val ours = ConversationMapper.currentUserIds(chat(conversationId)?.participants ?: return false).filter { it.isNotBlank() }
        if (ours.isEmpty()) return false
        val spoken = ownDids.speakingAs(ours)
        // A DID other than the chat's own is a linked device's: one that is no mailbox works once the main device names it
        return spoken.isEmpty() || spoken.any { it !in ours && !mailboxDids.isMailbox(it) && devices.rootNaming(it) == null }
    }

    /** [conversationId] when it is a direct chat or a group, which alone have a mailbox. */
    private suspend fun chat(conversationId: String): ConversationEntity? = conversations.getConversationById(conversationId)
        ?.takeIf { it.type == ConversationType.DIRECT.name || it.type == ConversationType.GROUP.name }
}

/** The mailbox this device speaks from in the chat whose stored participants are [participants], or null when it speaks from none. */
internal suspend fun ownMailboxOf(participants: String, ownDids: DeviceReceiveDids, mailboxDids: MailboxDids): String? = ownDids
    .speakingAs(ConversationMapper.currentUserIds(participants).filter { it.isNotBlank() })
    .firstOrNull { mailboxDids.isMailbox(it) }
