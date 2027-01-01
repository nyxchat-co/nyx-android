package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.CaptionLimit
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.LinkPreviewThumbEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessagePendingOpEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity
import com.nyx.nyxchat.data.local.database.entity.PendingOpKind
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.chat.PinRules
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.MessageEditFrame
import com.nyx.nyxchat.domain.control.PinCodec
import com.nyx.nyxchat.domain.control.PinFrame
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.MentionsCodec
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.sync.SyncItem
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/**
 * The writes of the control frames, in one place so that a frame that finds its message and one
 * that waited for it apply the same way. Every function runs inside the caller's transaction and
 * touches only the columns it names (targeted statements, never a whole row), so a status moved by
 * a receipt, a counter moved by another frame or an unread bump that lands meanwhile stays.
 *
 * Ordering is last-writer-wins on the sender's counter `at`: an equal or older counter changes
 * nothing, which makes a frame the journal runs again a no-op.
 */
internal object MessageControlOps {
    /** How many wire ids one read of the queued copies names: each is bound twice, and SQLite takes 999 variables. */
    private const val COPY_CHUNK = 400

    /** How long a parked op waits for its message, matching the journal's retention window. */
    const val PARKED_RETENTION_MS = 31L * 24 * 60 * 60 * 1000

    /** How long a received message's tombstone gates a resend: 35 days, past the resend window. */
    const val TOMBSTONE_RETENTION_MS = 35L * 24 * 60 * 60 * 1000

    /** The Navia category a text message's packed copy is kept in, under the message id ([MessageRepositoryImpl]). */
    const val PACKED_CATEGORY = "messages"

    /** The most parked ops one actor holds in one conversation; the oldest are dropped first. */
    const val PARKED_PER_ACTOR = 200

    /** The largest frame body a parked op keeps; a bigger frame is dropped instead of parked. */
    const val PARKED_MAX_PAYLOAD_BYTES = 65_536

    /**
     * The target an op may touch: a stored row that is not a system line. A deleted message has no
     * row, only a tombstone.
     */
    fun isTargetable(target: MessageEntity): Boolean = target.type != MessageType.SYSTEM.name

    /**
     * Removes the message [row] and what points at it, for a message that goes from this device
     * (expiry, delete for me), in the caller's transaction: a received message leaves a tombstone,
     * kept [TOMBSTONE_RETENTION_MS], so a resend after a ratchet reset cannot bring it back; the
     * quotes of it lose their snippet; the control-outbox rows that name it go, except the DELETE
     * rows that still ask the peers to remove a message of ours; the copies queued for our other
     * devices go ([removeSyncCopies]); and the row goes, with its items,
     * previews, recipients, thumbnail and reactions by foreign key. The files of the items and the
     * unread count are the caller's.
     */
    suspend fun removeRow(dao: MessageDao, row: MessageEntity, now: Long) = removeRows(dao, listOf(row), now)

    /** [removeRow] for each of [rows], with the queued copies read once for them all. */
    suspend fun removeRows(dao: MessageDao, rows: List<MessageEntity>, now: Long) {
        for (row in rows) removeOne(dao, row, now)
        removeSyncCopies(dao, rows)
    }

    /**
     * Drops the copies queued for our other devices of [rows] and of what was done to them, one read of the queue a chat. Only
     * the copies of each row's own author: another may have sent a message with the same id.
     */
    suspend fun removeSyncCopies(dao: MessageDao, rows: List<MessageEntity>) {
        for ((conversationId, these) in rows.groupBy { it.conversationId }) {
            for (chunk in these.chunked(COPY_CHUNK)) {
                val copies = dao.syncCopiesNaming(conversationId, chunk.map { it.wireId })
                if (copies.isEmpty()) continue
                val targets = chunk.map { it to isOurs(dao, it) }.groupBy { it.first.wireId }
                val theirs = copies.filter { copy ->
                    val item = JSONObject(copy.item)
                    targetsNamedBy(item, targets).any { (row, ours) -> isOfAuthor(item, row, ours) }
                }
                // A row can have several copies queued, so the ids are cut again
                theirs.map { it.id }.chunked(COPY_CHUNK).forEach { dao.deleteSyncCopies(it) }
            }
        }
    }

    /** Drops the queued copy of [row] itself, and leaves what was done to it: its view once is used up. */
    suspend fun removeSyncCopyOfMessage(dao: MessageDao, row: MessageEntity) {
        val copies = dao.syncCopiesNaming(row.conversationId, listOf(row.wireId))
        if (copies.isEmpty()) return
        val ours = isOurs(dao, row)
        val own = copies.filter { copy ->
            val item = JSONObject(copy.item)
            item.getJSONObject("inner").optString("id") == row.wireId && isOfAuthor(item, row, ours)
        }
        own.map { it.id }.chunked(COPY_CHUNK).forEach { dao.deleteSyncCopies(it) }
    }

    /** Those of [targets] that a queued [item] is, or acts on. */
    private fun <T> targetsNamedBy(item: JSONObject, targets: Map<String, List<T>>): List<T> {
        val inner = item.getJSONObject("inner")
        return targets[inner.optString("id")] ?: targets[bodyOf(inner)?.optString("id")].orEmpty()
    }

    private fun bodyOf(inner: JSONObject): JSONObject? = try {
        JSONObject(inner.optString("body"))
    } catch (e: JSONException) {
        null
    }

    /**
     * Whether a queued [item] is of [target]'s author. A frame that acts on a message of another author names that author
     * (`from`); a copy and an edit are their author's own: a relayed one names it, and a sent one is ours.
     */
    private fun isOfAuthor(item: JSONObject, target: MessageEntity, ours: Boolean): Boolean {
        val inner = item.getJSONObject("inner")
        val named = if (inner.optString("id") == target.wireId) null else bodyOf(inner)?.optString("from")?.takeIf { it.isNotEmpty() }
        return when {
            named != null -> named == target.wireSenderId
            item.optString("t") == SyncItem.RECV -> item.optString("from") == target.wireSenderId
            else -> ours
        }
    }

    private suspend fun removeOne(dao: MessageDao, row: MessageEntity, now: Long) {
        tombstoneReceived(dao, listOf(row), now)
        rewriteQuotes(dao, row, null)
        dao.deleteControlOutboxExceptDeletesFor(row.wireSenderId, row.wireId)
        dao.deleteMessageById(row.id)
    }

    /** Writes a tombstone for each received message of [rows], which has a local id of its own apart from the id it travelled under. */
    suspend fun tombstoneReceived(dao: MessageDao, rows: List<MessageEntity>, now: Long) = tombstoneAll(dao, rows.filter { it.wireId != it.id }, now)

    /** Writes a tombstone for each message of [rows], ours included: the history of the main device could still bring them back. */
    suspend fun tombstoneAll(dao: MessageDao, rows: List<MessageEntity>, now: Long) {
        for (row in rows) if (isTargetable(row)) writeTombstone(dao, row.conversationId, row.wireSenderId, row.wireId, now)
    }

    /** Writes the tombstone of (message [senderDid], [wireId]) in [conversationId], gating until [TOMBSTONE_RETENTION_MS] after [now]. */
    suspend fun writeTombstone(dao: MessageDao, conversationId: String, senderDid: String, wireId: String, now: Long) {
        dao.insertTombstone(
            MessageTombstoneEntity(
                senderDid = senderDid,
                messageId = wireId,
                conversationId = conversationId,
                createdAt = now,
                purgeAt = now + TOMBSTONE_RETENTION_MS,
            ),
        )
    }

    /**
     * Sets [reactorDid]'s reaction to [target] ([emoji] null removes it) when [at] is newer than the
     * row it has; a removal keeps the row with a null emoji so an older add cannot return.
     *
     * @return whether the reaction row changed.
     */
    suspend fun applyReaction(dao: MessageDao, target: MessageEntity, reactorDid: String, emoji: String?, at: Long): Boolean {
        if (!isTargetable(target)) return false
        val current = dao.reactionAt(target.id, reactorDid)
        if (current != null && current >= at) return false
        dao.upsertReaction(MessageReactionEntity(target.id, reactorDid, emoji, at))
        return true
    }

    /**
     * Pins or unpins [target] as [frame] says, [actorDid] being who did it, when the frame's counter
     * is newer than the row's last pin counter (an equal one wins when [actorDid] is the greater DID
     * than the last actor's) and [target] can be pinned (not a line about the chat,
     * not view-once). A pin whose end has passed at [now] is an unpin. A pin that makes more than
     * [PinRules.MAX_PINS] unpins the ones with the smallest counters, so every device keeps the same
     * three, and a message that stays pinned gets its line "pinned a message". An unpin gets "unpinned a
     * message" when it is applied; an end that passed, an eviction and a parked frame that lost write no line.
     *
     * @return whether the row changed.
     */
    suspend fun applyPin(dao: MessageDao, target: MessageEntity, actorDid: String, frame: PinFrame, now: Long): Boolean {
        if (!isTargetable(target) || target.viewOnce) return false
        if (frame.at > now + PinRules.MAX_AT_AHEAD_MS) return false
        val pinned = frame.pinsAt(now)
        if (dao.applyPin(target.id, frame.at, frame.until.takeIf { pinned }, actorDid) == 0) return false
        if (!pinned) {
            // Only an explicit unpin of a pin that is still active says so in the chat; a pin that came in already ended, was evicted or ran out does not
            val wasActive = target.pinnedUntil?.let { it == 0L || it > now } == true
            if (!frame.pin && wasActive) dao.insertNewMessage(systemLine(target.conversationId, SystemLineCodec.pinContent(actorDid, target.wireId, target.wireSenderId, pinned = false), now))
            return true
        }

        val active = dao.getActivePins(target.conversationId, now)
        val pushedOut = active.dropLast(PinRules.MAX_PINS)
        pushedOut.forEach { dao.clearPin(it.id) }
        if (pushedOut.none { it.id == target.id }) {
            dao.insertNewMessage(systemLine(target.conversationId, SystemLineCodec.pinContent(actorDid, target.wireId, target.wireSenderId), now))
        }
        return true
    }

    /**
     * Replaces the text, the link preview and, in a group ([inGroup]), the mentions of [target] with the edit's, when [target] is a message
     * [authorDid] sent that is not deleted, not view-once and within the limit of its type, and the
     * edit's counter is newer than the row's last. The status, the time, the unread state and the
     * lifetime stay as they are. The thumbnail of the old preview goes, a new one is stored, and the
     * quote of every row that quotes [target] is rewritten, all in the caller's transaction.
     *
     * @return whether the row was edited.
     */
    suspend fun applyEdit(dao: MessageDao, target: MessageEntity, authorDid: String, frame: MessageEditFrame, inGroup: Boolean = false): Boolean {
        if (!isTargetable(target) || target.viewOnce || target.wireSenderId != authorDid) return false
        val isCaption = target.type != MessageType.TEXT.name
        if (isCaption && frame.text.codePointCount(0, frame.text.length) > CaptionLimit.CHAT.maxLength) return false
        if (!isCaption && MessageText.isOverChatBudget(frame.text)) return false

        // A caption has no link preview: only a text row keeps one
        val preview = frame.linkPreview.takeUnless { isCaption }
        val stored = preview?.let(LinkPreviewCodec::encodeStored)
        // Mentions belong to a group's text row: a caption or a direct chat ends with none
        val mentions = frame.mentions.takeIf { inGroup && !isCaption }.orEmpty()
        if (dao.applyEdit(target.id, frame.text, stored, MentionsCodec.encodeStored(mentions), frame.at) == 0) return false
        rewriteSyncCopies(dao, target, frame.text)

        dao.deleteThumb(target.id)
        preview?.thumb?.let { dao.insertThumb(LinkPreviewThumbEntity(target.id, it)) }
        rewriteQuotes(dao, target, ReplyToCodec.snippetOf(frame.text))
        return true
    }

    /**
     * The queued copies of [target] and of its earlier edits carry [text], so the text before an edit goes to no other device
     * after it. A link preview and mentions of the old text go with it. Only the copies of this author's message: an id is
     * its sender's choice, so another may have sent one with the same.
     */
    private suspend fun rewriteSyncCopies(dao: MessageDao, target: MessageEntity, text: String) {
        val copies = dao.syncCopiesNaming(target.conversationId, listOf(target.wireId))
        if (copies.isEmpty()) return
        val ours = isOurs(dao, target)
        for (row in copies) {
            val item = JSONObject(row.item)
            // A relayed copy names its author; a sent one is a message of ours
            val ofAuthor = if (item.optString("t") == SyncItem.RECV) item.optString("from") == target.wireSenderId else ours
            if (!ofAuthor) continue
            val inner = item.getJSONObject("inner")
            val original = inner.optString("id") == target.wireId
            if (!original && inner.optString("type") != MessageEditCodec.TYPE_MESSAGE_EDIT) continue
            val body = inner.optString("body")
            val document = try {
                JSONObject(body)
            } catch (e: JSONException) {
                null
            }
            // A plain text message's body is the text itself, which may read as a document of the person's own
            val isDocument = document != null && (!original || target.type != MessageType.TEXT.name || document.optString("text") == target.content)
            val rewritten = if (isDocument) {
                checkNotNull(document).put("text", text).apply {
                    remove(LinkPreviewCodec.FIELD_LINK_PREVIEW)
                    remove(MentionsCodec.FIELD_MENTIONS)
                }.toString()
            } else {
                text
            }
            dao.rewriteSyncCopy(row.id, item.put("inner", inner.put("body", rewritten)).toString())
        }
    }

    /** Whether this account wrote [row]: it travels under its local id, or, written on another device of ours, it is filed under our DID in the chat. */
    private suspend fun isOurs(dao: MessageDao, row: MessageEntity): Boolean = row.wireId == row.id ||
        dao.syncCopyOwnGroupDid(row.conversationId) == row.wireSenderId ||
        dao.syncCopyParticipants(row.conversationId)?.let { row.wireSenderId in ConversationMapper.currentUserIds(it) } == true

    /**
     * Rewrites the snippet of every quote of [target] in its conversation to [snippet], or removes
     * it, with its kind, when [snippet] is null. A quote names its original by sender and id, so only a row whose
     * quote names [target]'s own sender is touched.
     */
    suspend fun rewriteQuotes(dao: MessageDao, target: MessageEntity, snippet: String?) {
        for (row in dao.getQuotingRows(target.conversationId, target.wireId)) {
            val quote = ReplyToCodec.decode(row.replyQuote) ?: continue
            if (quote.senderId != target.wireSenderId) continue
            writeQuote(dao, row, quote, snippet)
        }
    }

    /**
     * [rewriteQuotes] with a null snippet for all of [removed] at once, for a bulk delete: one read
     * of the quoting rows per conversation instead of one per removed message. A row that is itself
     * in [removed] is left, it goes anyway.
     */
    suspend fun rewriteQuotesOfRemoved(dao: MessageDao, removed: List<MessageEntity>) {
        val removedIds = removed.mapTo(HashSet()) { it.id }
        for ((conversationId, rows) in removed.groupBy { it.conversationId }) {
            val originals = rows.mapTo(HashSet()) { it.wireSenderId to it.wireId }
            for (row in dao.getQuotingRowsOf(conversationId)) {
                if (row.id in removedIds) continue
                val quote = ReplyToCodec.decode(row.replyQuote) ?: continue
                if ((quote.senderId to quote.id) in originals) writeQuote(dao, row, quote, null)
            }
        }
    }

    private suspend fun writeQuote(dao: MessageDao, row: MessageEntity, quote: ReplyTo, snippet: String?) {
        dao.updateReplyQuote(row.id, ReplyToCodec.encode(if (snippet == null) quote.copy(text = null, kind = ReplyKind.TEXT) else quote.copy(text = snippet)))
    }

    /**
     * [reply] as a received message stores it: without its snippet when the original it quotes has a
     * tombstone and no row (it was deleted here, or a delete arrived before it), so a reply
     * that comes late quotes nothing a delete took away. A reply that names no sender names nothing
     * and is left as it is.
     */
    suspend fun quoteAsStored(dao: MessageDao, reply: ReplyTo?, now: Long): ReplyTo? {
        if (reply == null || reply.senderId.isBlank() || reply.text == null) return reply
        val original = dao.findBySenderAndWireId(reply.senderId, reply.id)
        val gone = original == null && dao.isTombstoned(reply.senderId, reply.id, now)
        return if (gone) reply.copy(text = null, kind = ReplyKind.TEXT) else reply
    }

    /**
     * Parks the frame of [kind] from [actorDid] for the message [targetSenderDid] sent as
     * [targetWireId], to be applied when it arrives. One row per (target, kind, actor), kept at its
     * newest [at]; rows older than [PARKED_RETENTION_MS] go, and an actor holds at most
     * [PARKED_PER_ACTOR] per conversation, the oldest arrival dropped first.
     *
     * @return whether the op is parked now.
     */
    suspend fun park(
        dao: MessageDao,
        conversationId: String,
        targetSenderDid: String,
        targetWireId: String,
        kind: PendingOpKind,
        actorDid: String,
        payload: String,
        at: Long,
        now: Long,
    ): Boolean {
        if (payload.toByteArray(Charsets.UTF_8).size > PARKED_MAX_PAYLOAD_BYTES) return false
        val existing = dao.pendingOpAt(targetSenderDid, targetWireId, kind.name, actorDid)
        if (existing != null && existing >= at) return true
        dao.upsertPendingOp(
            MessagePendingOpEntity(
                targetSenderDid = targetSenderDid,
                targetWireId = targetWireId,
                kind = kind.name,
                actorDid = actorDid,
                conversationId = conversationId,
                payload = payload,
                at = at,
                receivedAt = now,
            ),
        )
        dao.prunePendingOps(now - PARKED_RETENTION_MS)
        val over = dao.countPendingOps(conversationId, actorDid) - PARKED_PER_ACTOR
        if (over > 0) dao.dropOldestPendingOps(conversationId, actorDid, over)
        return true
    }

    /**
     * Applies and removes what is parked for [stored], the message just inserted, in the
     * transaction that inserted it. An op filed under another conversation than the row's, one past
     * its retention and one that no longer reads is removed without applying; of several parked
     * pins only the newest applies.
     */
    suspend fun applyParked(dao: MessageDao, stored: MessageEntity, now: Long, inGroup: Boolean = false) {
        val ops = dao.getPendingOpsFor(stored.wireSenderId, stored.wireId)
        if (ops.isEmpty()) return
        val live = ops.filter { it.conversationId == stored.conversationId && it.receivedAt >= now - PARKED_RETENTION_MS }
        // Only the pin frame that wins by its counter applies, the greater actor DID on a tie
        val newestPin = live.filter { it.kind == PendingOpKind.PIN.name && it.at <= now + PinRules.MAX_AT_AHEAD_MS }.maxWithOrNull(compareBy({ it.at }, { it.actorDid }))
        for (op in live) {
            val body = try {
                JSONObject(op.payload)
            } catch (e: JSONException) {
                continue
            }
            when (op.kind) {
                PendingOpKind.REACTION.name -> ReactionCodec.parse(body)?.let { applyReaction(dao, stored, op.actorDid, it.emoji, it.at) }
                PendingOpKind.EDIT.name -> MessageEditCodec.parse(body)?.let { applyEdit(dao, stored, op.actorDid, it, inGroup) }
                PendingOpKind.PIN.name -> if (op === newestPin) PinCodec.parse(body)?.let { applyPin(dao, stored, op.actorDid, it, now) }
            }
        }
        dao.deletePendingOpsFor(stored.wireSenderId, stored.wireId)
    }

    /**
     * The lifetime a message sent into [conversation] carries, in seconds: the chat's setting for a
     * direct or group chat, null for off and for a whistle or a note, whose messages never carry one.
     */
    fun lifetimeOf(conversation: ConversationEntity?): Int? {
        if (conversation == null || !carriesTimer(conversation)) return null
        return conversation.disappearSecs.takeIf { it > 0 }
    }

    /**
     * When a copy of our own message, which left its device at [sentAt], goes: its [ttlSecs] run from then, and never from a time
     * still to come. Where that time is not known they run from [now]: a copy may stay a little longer, but is never lost. Null
     * where no timer runs: a message without one, and a chat that takes none.
     */
    fun clockOfSentCopy(conversation: ConversationEntity?, ttlSecs: Int?, sentAt: Long?, now: Long): Long? {
        if (conversation == null || ttlSecs == null || !carriesTimer(conversation)) return null
        return minOf(sentAt ?: now, now) + ttlSecs * 1000L
    }

    /**
     * The timer a message sent into [conversation] carries on the wire: the setting and its
     * revision once the chat has had one (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"), so a peer that missed the
     * `chat-timer` frame learns it from the next message. Null before the first change, and for a
     * whistle or a note.
     */
    fun timerOf(conversation: ConversationEntity?): ChatTimer? {
        if (conversation == null || !carriesTimer(conversation) || conversation.disappearRev <= 0) return null
        return ChatTimer(conversation.disappearSecs, conversation.disappearRev)
    }

    private fun carriesTimer(conversation: ConversationEntity) = conversation.type == ConversationType.DIRECT.name || conversation.type == ConversationType.GROUP.name

    /**
     * Adopts [timer] as the disappearing-messages setting of [conversationId] when it supersedes the
     * stored one ([ChatTimerCodec.supersedes]) and is within [ChatTimerCodec.MAX_REV_JUMP] of its
     * revision, and writes the system line when the lifetime changed, in one transaction. A
     * whistle keeps a device-local setting that nothing on the wire changes, and a conversation with
     * neither a DIRECT nor a GROUP type has none.
     *
     * @param byDid the DID the change came from in the chat, null when it was learned from a message
     * @param lineAt the time the system line is drawn at
     * @return whether the setting changed.
     */
    suspend fun adoptTimer(
        messageDao: MessageDao,
        conversationDao: ConversationDao,
        conversationId: String,
        timer: ChatTimer,
        byDid: String?,
        lineAt: Long,
    ): Boolean {
        val conversation = conversationDao.getConversationById(conversationId) ?: return false
        if (conversation.type != ConversationType.DIRECT.name && conversation.type != ConversationType.GROUP.name) return false
        val current = ChatTimer(conversation.disappearSecs, conversation.disappearRev)
        if (!ChatTimerCodec.isWithinJump(timer, current) || !ChatTimerCodec.supersedes(timer, current)) return false
        if (conversationDao.updateDisappear(conversationId, timer.secs, timer.rev, current.secs, current.rev) == 0) return false
        if (timer.secs != current.secs) {
            // Read, never unread: a system line must not count towards the unread badge. Not attributed to anyone.
            messageDao.insertNewMessage(systemLine(conversationId, SystemLineCodec.timerContent(timer.secs, byDid), lineAt))
        }
        return true
    }

    /** Writes [name] as the name of [did] in the participant list of [conversation], which the chat screen names senders from. */
    suspend fun renameParticipant(conversationDao: ConversationDao, conversation: ConversationEntity, did: String, name: String) {
        val renamed = ConversationMapper.toDomainModel(conversation).participants.map { if (it.userId == did) it.copy(displayName = name) else it }
        conversationDao.updateParticipants(conversation.id, ConversationMapper.serializeParticipants(renamed))
    }

    /** A `SYSTEM` line for [conversationId]: read, unattributed and without a timer. */
    fun systemLine(conversationId: String, content: String, at: Long): MessageEntity {
        val id = UUID.randomUUID().toString()
        return MessageEntity(
            id = id,
            wireId = id,
            conversationId = conversationId,
            senderId = "",
            content = content,
            timestamp = at,
            status = MessageStatus.READ.name,
            type = MessageType.SYSTEM.name,
        )
    }
}
