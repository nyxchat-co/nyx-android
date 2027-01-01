package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.attachments.media.AvatarMaker
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.websocket.InboundMessageJson
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.PinCodec
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.control.handler.IncomingControlFrameHandler
import com.nyx.nyxchat.domain.devices.LinkCodec
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.notificationKindOf
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import dagger.Lazy
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** [SyncStore] over the chat tables and the repositories that carry the local effects of each change. */
@Singleton
class RoomSyncStore @Inject constructor(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val groupMemberDao: GroupMemberDao,
    private val accountDao: AccountDao,
    private val messages: MessageRepository,
    private val deletions: MessageDeletionRepository,
    private val contacts: ContactRepository,
    private val notifications: IncomingNotificationsClearer,
    private val privacyLevel: Lazy<PrivacyLevelFollower>,
    private val chatHandler: Lazy<IncomingChatMessageHandler>,
    private val attachmentHandler: Lazy<IncomingAttachmentMessageHandler>,
    private val groupHandler: Lazy<IncomingGroupMessageHandler>,
    private val controlHandler: Lazy<IncomingControlFrameHandler>,
    private val clock: StorageClock,
    private val mainLevel: MainDeviceLevel,
    private val notifier: IncomingNotifier,
    private val controlOutbox: Lazy<ControlOutboxRepository>,
    private val avatarDao: AvatarDao,
    private val contactPictureDao: ContactPictureDao,
    private val avatarMaker: AvatarMaker,
    private val transaction: DatabaseTransactionRunner,
) : SyncStore {

    /** When each chat was last told of its late messages. Memory only. */
    private val toldOfLateAt = ConcurrentHashMap<String, Long>()

    override suspend fun conversationState(conversationId: String): SyncItem.Conv? {
        val row = conversationDao.getConversationById(conversationId) ?: return null
        return SyncItem.Conv(conversationId, 0, row.mutedUntil ?: 0L, row.isPinned, row.isArchived, row.blocked, conversationDao.nicknameOf(conversationId))
    }

    override suspend fun applyConv(item: SyncItem.Conv): Boolean {
        val chat = localChat(item.conv)
        val row = conversationDao.getConversationById(chat) ?: return false
        val ids = listOf(chat)
        val muted = item.muteUntil.takeIf { it > 0 }
        if (muted != row.mutedUntil) messages.setConversationMuted(chat, muted)
        if (item.blocked != row.blocked) messages.setConversationBlocked(chat, item.blocked)
        // Archiving unpins, so the pin is set after it
        if (item.archived != row.isArchived) messages.setConversationsArchived(ids, item.archived)
        if (item.pinned != conversationDao.getConversationById(chat)?.isPinned) messages.setConversationsPinned(ids, item.pinned)
        if (item.nickname.orEmpty() != conversationDao.nicknameOf(chat).orEmpty()) contacts.setNickname(chat, item.nickname.orEmpty())
        if (item.unread != null && item.unread != row.markedUnread) messages.setConversationsMarkedUnread(ids, item.unread)
        // Off only: a device that has not heard of the switch, or one taken from us, must not switch it back on
        if (item.shareAvatar == false) stopSharingAvatar(chat)
        return true
    }

    override suspend fun stopSharingAvatar(conversationId: String): Boolean {
        val chat = localChat(conversationId)
        if (!isDirect(chat)) return false
        // The flag alone is written, so the contact is sent nothing from here
        conversationDao.setShareAvatar(chat, false)
        return true
    }

    override suspend fun markRead(conversationId: String, until: Long, wireIds: List<String>?): Boolean {
        val chat = localChat(conversationId)
        val entity = conversationDao.getConversationById(chat) ?: return false
        val own = ConversationMapper.toDomainModel(entity).participants.firstOrNull { it.isCurrentUser }?.userId ?: return true
        conversationDao.setMarkedUnread(listOf(chat), false)
        val named = if (wireIds == null) listOfNotNull(messageDao.nearestIncoming(chat, own, until, COPY_SPREAD_MS)) else receivedAs(chat, own, wireIds)
        messageDao.markIncomingAsReadUntil(chat, own, until, named)
        conversationDao.recountUnread(chat, own)
        if (entity.unreadCount > 0 && conversationDao.countUnreadNotifying(false) == 0) {
            notifications.clearIncoming(setOf(NotificationKind.CHAT, NotificationKind.MESSAGE))
        }
        return true
    }

    /** The messages from others that [wireIds] name. An id two of them carry names none: a member of a group can reuse the id of another member's message. */
    private suspend fun receivedAs(chat: String, own: String, wireIds: List<String>): List<String> = wireIds.distinct().chunked(CHUNK)
        .flatMap { messageDao.resolveWireIds(chat, it) }
        .filter { it.senderId != own }
        .groupBy { it.wireId }
        .values.mapNotNull { it.singleOrNull()?.id }

    override suspend fun deleteLocal(conversationId: String, wireIds: List<String>): Boolean {
        val chat = localChat(conversationId)
        if (conversationDao.getConversationById(chat) == null) return false
        val ids = wireIds.chunked(CHUNK).flatMap { messageDao.resolveWireIds(chat, it) }.map { it.id }
        if (ids.isNotEmpty()) deletions.deleteForMe(chat, ids)
        return true
    }

    override suspend fun ourDid(conversationId: String): String? = conversationDao.getConversationById(localChat(conversationId))?.let { ourDidIn(ConversationMapper.toDomainModel(it)) }

    override suspend fun isNote(conversationId: String): Boolean = conversationDao.getConversationById(conversationId)?.type == ConversationType.NOTE_TO_SELF.name

    override suspend fun isWhistle(conversationId: String): Boolean = conversationDao.getConversationById(conversationId)?.type == ConversationType.WHISTLE.name

    /** The chat of this device that [conversationId], as an item names it, is: the one note-to-self conversation for the note's sync id. */
    private suspend fun localChat(conversationId: String): String = if (conversationId == Conversation.NOTE_TO_SELF_SYNC_ID) messages.getOrCreateNoteToSelf().id else conversationId

    override suspend fun wireIdsOf(conversationId: String, messageIds: List<String>): List<String> = messageIds.chunked(CHUNK)
        .flatMap { messageDao.getMessagesByIds(conversationId, it) }
        .map { it.wireId }

    override suspend fun displayName(): String? = accountDao.get()?.displayName

    override suspend fun nameRev(): Long? = accountDao.get()?.nameRev?.takeIf { it > 0 }

    override suspend fun setDisplayName(name: String, rev: Long?): Boolean = controlOutbox.get().takeDisplayName(name, rev)

    override suspend fun pictureOf(conversationId: String?): SyncItem.Picture? = when {
        conversationId == null -> SyncItem.Picture(null, Revisions.held(accountDao.get()?.avatarRev ?: 0, clock.nowMillis()), avatarDao.own())
        isDirect(conversationId) -> SyncItem.Picture(conversationId, 0, contactPictureDao.of(conversationId))
        else -> null
    }

    override suspend fun applyPicture(item: SyncItem.Picture, claim: suspend () -> Boolean, keptHere: () -> Unit, written: suspend (SyncItem.Picture) -> Unit): SyncItem.Picture? {
        if (item.conv != null && !isDirect(item.conv)) return null
        val before = pictureHere(item.conv)
        // Decoded and encoded again: nothing a device sent is stored or passed on as it came
        val jpeg = item.jpeg?.let { avatarMaker.make(it.inputStream(), it.size.toLong()) ?: return null }
        // Read where it is written: one saved or removed here while this one was made is the newer one
        return transaction {
            if (!claim()) return@transaction null
            if (pictureHere(item.conv) != before) {
                keptHere()
                return@transaction null
            }
            if (item.conv == null) controlOutbox.get().takeAvatar(jpeg, item.rev) else contacts.setPicture(item.conv, jpeg)
            SyncItem.Picture(item.conv, item.rev, jpeg).also { written(it) }
        }
    }

    /** The picture that is here, by its bytes: a revision of it also moves where it does not, as when ours is no longer shared with a contact. */
    private suspend fun pictureHere(conversationId: String?) = (if (conversationId == null) avatarDao.own() else contactPictureDao.of(conversationId))?.asList()

    private suspend fun isDirect(conversationId: String) = conversationDao.getConversationById(conversationId)?.type == ConversationType.DIRECT.name

    override fun levelInForce(): String = privacyLevel.get().level.name.lowercase(Locale.ROOT)

    override suspend fun applySettings(item: SyncItem.Settings) {
        // Also one no higher than ours: the follower raises nothing for it, and keeps it where ours is a guess or was never written
        levelNamed(item.level)?.let { takeOver(it) }
    }

    override suspend fun takeMainLevel(level: String, rev: Long) {
        val told = levelNamed(level) ?: return
        // The follower compares with our own level, where no change of the person's can land meanwhile
        if (mainLevel.remember(told, rev)) takeOver(told)
    }

    /** Takes [level] over; [LevelNotTaken] when it is not in force and stored, so the item that carried it does not count as applied. */
    private suspend fun takeOver(level: PrivacyLevel) {
        if (privacyLevel.get().takeOver(level).leftUndone) throw LevelNotTaken()
    }

    override suspend fun tellLevel() = privacyLevel.get().tellInForce()

    /** An iPhone says "medium" for what this app says "tor", as both do in a link code, so both are read. */
    private fun levelNamed(name: String?) = PrivacyLevel.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: LinkCodec.levelOf(name)

    override suspend fun storeSent(conversationId: String, inner: JSONObject, sentAt: Long?): Boolean {
        val type = inner.optString("type")
        if (type !in HANDLED_TYPES) return false
        val chat = localChat(conversationId)
        val entity = conversationDao.getConversationById(chat) ?: return false
        val ourDid = ourDidIn(ConversationMapper.toDomainModel(entity)) ?: return false
        val writtenAt = inner.optLong("created_time", clock.nowMillis())
        dispatch(type, InboundSync.mark(documentOf(inner, from = ourDid, receivedAt = writtenAt), chat, sentAt))
        return true
    }

    override suspend fun deliverReceived(conversationId: String, from: String, receivedAt: Long, inner: JSONObject): String? {
        val type = inner.optString("type")
        if (type !in RELAYED_TYPES) return null
        val late = receivedAt < clock.nowMillis() - InboundSync.LATE_AFTER_MS
        // A call that started long ago is not one to join
        if (late && type == DidCommTypes.GCALL_START) return null
        // Our DID in the chat, which tells a frame kept for a roster what group it is of. A sender with a member row, one who
        // left included, has no roster to wait for
        val to = if (groupMemberDao.findMemberByGroupDid(from) != null) {
            emptyList()
        } else {
            listOfNotNull(conversationDao.getConversationById(conversationId)?.let { ourDidIn(ConversationMapper.toDomainModel(it)) })
        }
        val document = documentOf(inner, from, receivedAt, to)
        if (late) InboundSync.markLate(document)
        val id = inner.optString("id")
        val isNews = late && (type == DidCommTypes.CHAT_MESSAGE || type == DidCommTypes.ATTACHMENT) && messageDao.findBySenderAndWireId(from, id) == null
        dispatch(type, document)
        return if (isNews) messageDao.findBySenderAndWireId(from, id)?.conversationId else null
    }

    override suspend fun tellOfLate(conversations: Set<String>) {
        val now = clock.nowMillis()
        val kinds = LinkedHashSet<NotificationKind>()
        for (id in conversations) {
            val chat = conversationDao.getConversationById(id)?.let(ConversationMapper::toDomainModel) ?: continue
            if (chat.unreadCount <= 0 || chat.isMuted || chat.isHidden) continue
            val told = toldOfLateAt[id]
            if (told != null && now - told in 0 until LATE_NOTICE_SPACING_MS) continue
            toldOfLateAt[id] = now
            kinds += notificationKindOf(chat.type, isHidden = false)
        }
        kinds.forEach(notifier::notifyLate)
    }

    private fun documentOf(inner: JSONObject, from: String, receivedAt: Long, to: List<String> = emptyList()): JSONObject {
        val body = inner.opt("body")
        return InboundMessageJson.build(
            id = inner.optString("id"),
            type = inner.optString("type"),
            from = from,
            to = to,
            body = if (body is String) body else body?.toString().orEmpty(),
            receivedAt = receivedAt,
            channel = InboundChannel.RATCHET,
            sentAt = null,
        )
    }

    /** Hands [document] to the handler of [type], the one the inbound pipeline would give a frame of that type. */
    private suspend fun dispatch(type: String, document: JSONObject) {
        val text = InboundMessageJson.render(document)
        when {
            type == DidCommTypes.CHAT_MESSAGE -> chatHandler.get().handleMessage(text)
            type == DidCommTypes.ATTACHMENT -> attachmentHandler.get().handleMessage(text)
            type in GROUP_TYPES -> groupHandler.get().handleMessage(text)
            else -> controlHandler.get().handleMessage(text)
        }
    }

    private suspend fun ourDidIn(conversation: Conversation): String? = when (conversation.type) {
        ConversationType.GROUP -> groupMemberDao.getOurGroupDid(conversation.id)
        ConversationType.DIRECT, ConversationType.NOTE_TO_SELF -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
        else -> null
    }

    companion object {
        private const val CHUNK = 500
        private const val LATE_NOTICE_SPACING_MS = 5L * 60 * 1000

        /**
         * How far from its time an app that does not name what it read may have its newest message stamped here. Each device
         * gets a frame of its own and moves the mediator's time onto its own clock, by a reading in whole seconds that took a trip over Tor.
         */
        private const val COPY_SPREAD_MS = 3_000L

        private val GROUP_TYPES = setOf(
            DidCommTypes.GROUP_INVITE,
            DidCommTypes.GROUP_INVITE_ACCEPT,
            DidCommTypes.GROUP_MEMBERS,
            DidCommTypes.GROUP_LEAVE,
            DidCommTypes.GROUP_REMOVE,
        )

        /** The types a message between two people can be, and so what a `recv` item relays: the chat message, its attachment, the control frames of a message, the name and picture of a person or a group, the roster of a group and the start of its call. */
        internal val RELAYED_TYPES = setOf(
            DidCommTypes.CHAT_MESSAGE,
            DidCommTypes.ATTACHMENT,
            ReactionCodec.TYPE_REACTION,
            PinCodec.TYPE_PIN,
            MessageEditCodec.TYPE_MESSAGE_EDIT,
            MessageDeleteCodec.TYPE_MESSAGE_DELETE,
            ChatTimerCodec.TYPE_CHAT_TIMER,
            DidCommTypes.PROFILE,
            DidCommTypes.GROUP_INFO,
            DidCommTypes.GROUP_MEMBERS,
            DidCommTypes.GCALL_START,
        )

        /** The types a `sent` item may carry: each has an inbound handler that takes it from our own device. */
        private val HANDLED_TYPES = GROUP_TYPES + setOf(
            DidCommTypes.CHAT_MESSAGE,
            DidCommTypes.ATTACHMENT,
            DidCommTypes.GROUP_INFO,
            DidCommTypes.GCALL_START,
            DidCommTypes.GCALL_END,
            ReactionCodec.TYPE_REACTION,
            PinCodec.TYPE_PIN,
            MessageEditCodec.TYPE_MESSAGE_EDIT,
            MessageDeleteCodec.TYPE_MESSAGE_DELETE,
            ChatDeleteCodec.TYPE_CHAT_DELETE,
            ChatTimerCodec.TYPE_CHAT_TIMER,
        )
    }
}
