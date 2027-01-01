package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.nyx.nyxchat.data.local.database.SYNC_COPY
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.ContactLocal
import kotlinx.coroutines.flow.Flow

/** Matches the conversations that are not muted now: no mute, or one that has run out. */
internal const val SQL_NOT_MUTED = "(conversations.muted_until IS NULL OR conversations.muted_until <= $SQL_NOW_MS)"

/** How many messages of `:conversationId` somebody other than `:currentUserId` sent and nobody read. */
private const val UNREAD_OF_OTHERS =
    "(SELECT COUNT(*) FROM messages WHERE conversation_id = :conversationId AND status <> 'READ' AND sender_id <> :currentUserId)"

/**
 * Data Access Object for Conversation operations in the encrypted local database.
 *
 * Provides CRUD operations and queries for conversations with proper indexing
 * for performance. All operations are suspend functions for async execution.
 */
@Dao
interface ConversationDao {

    /**
     * Insert a new conversation into the database.
     * Replaces existing conversation with same ID if it exists.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversation(conversation: ConversationEntity)

    /**
     * Inserts [conversation] only when no row has its id, and leaves an existing row as it is.
     *
     * Not [insertConversation]: REPLACE deletes the old row first, and the `messages` foreign key
     * cascades that delete to every message of the conversation.
     *
     * @return the row id, or -1 when the conversation already existed
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversationIfAbsent(conversation: ConversationEntity): Long

    /**
     * Insert multiple conversations in a batch operation.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversations(conversations: List<ConversationEntity>)

    /**
     * Update an existing conversation.
     */
    @Update
    suspend fun updateConversation(conversation: ConversationEntity)

    /**
     * Delete a conversation from the database.
     */
    @Delete
    suspend fun deleteConversation(conversation: ConversationEntity)

    /**
     * Every conversation that is not hidden, pinned first and then by timestamp (most recent
     * first). Returns Flow for reactive updates.
     */
    @Query("SELECT * FROM conversations WHERE is_hidden = 0 ORDER BY is_pinned DESC, timestamp DESC")
    fun getVisibleConversations(): Flow<List<ConversationEntity>>

    /**
     * Get a specific conversation by ID.
     */
    @Query("SELECT * FROM conversations WHERE id = :conversationId")
    suspend fun getConversationById(conversationId: String): ConversationEntity?

    /**
     * Sets [conversationId]'s unread count to the messages it holds that are not read and not ours
     * ([currentUserId]), counted and written in one statement so an increment from an arriving
     * message cannot fall between the two. Read status is local-only, and never sent back to the sender.
     * The mention mark goes with the last unread message. A row that is right already is not written, so an open chat may
     * ask on every emission without causing the next one.
     */
    @Query(
        "UPDATE conversations SET unread_count = $UNREAD_OF_OTHERS, unread_mention = unread_mention AND $UNREAD_OF_OTHERS > 0 " +
            "WHERE id = :conversationId AND (unread_count <> $UNREAD_OF_OTHERS OR unread_mention > $UNREAD_OF_OTHERS)",
    )
    suspend fun recountUnread(conversationId: String, currentUserId: String)

    /** Takes [read] messages off [conversationId]'s unread count, and the mention mark with the last one. */
    @Query(
        "UPDATE conversations SET unread_count = MAX(unread_count - :read, 0), unread_mention = unread_mention AND unread_count > :read " +
            "WHERE id = :conversationId",
    )
    suspend fun lowerUnread(conversationId: String, read: Int)

    /**
     * Moves the conversation's last activity forward to [timestamp], never back. A message that
     * waited in the mediator's queue is stamped with when it was sent, which can be older than a
     * message already here, and must not pull the chat down the list. A stored time already past
     * [now] (a clock that was ahead once) is pulled back to [now] first, so it cannot hold the chat
     * at the top for good.
     */
    @Query("UPDATE conversations SET timestamp = MAX(MIN(timestamp, :now), :timestamp) WHERE id = :conversationId")
    suspend fun updateTimestamp(conversationId: String, timestamp: Long, now: Long)

    /**
     * Toggle conversation pin status.
     */
    @Query("UPDATE conversations SET is_pinned = :isPinned WHERE id = :conversationId")
    suspend fun updatePinStatus(conversationId: String, isPinned: Boolean)

    /** Whether each ACTIVE direct chat and each ACTIVE group we have a ring key in rings, as a stream: what its DID's `ring` wake depends on. */
    @Query(
        "SELECT id, muted_until AS mutedUntil, is_hidden AS isHidden, " +
            "(SELECT COUNT(*) FROM group_members m WHERE m.group_id = c.id AND m.left_at IS NULL) AS members FROM conversations c " +
            "WHERE status = 'ACTIVE' AND (type = 'DIRECT' OR type = 'GROUP' AND EXISTS (" +
            "SELECT 1 FROM group_ring_keys k JOIN group_members s ON s.group_id = k.group_id AND s.group_did = k.did " +
            "WHERE k.group_id = c.id AND s.is_self = 1 AND k.`key` IS NOT NULL))",
    )
    fun observeRingFacts(): Flow<List<RingFact>>

    /**
     * Sets when the mute of [conversationId] ends; null unmutes.
     */
    @Query("UPDATE conversations SET muted_until = :mutedUntil WHERE id = :conversationId")
    suspend fun updateMutedUntil(conversationId: String, mutedUntil: Long?)

    /**
     * Get conversations by type (DIRECT or GROUP).
     */
    @Query("SELECT * FROM conversations WHERE type = :type ORDER BY timestamp DESC")
    suspend fun getConversationsByType(type: String): List<ConversationEntity>

    /**
     * The account's note-to-self conversation, hidden or not, the oldest if a restored archive
     * carried more than one, or null before it was first opened.
     */
    @Query("SELECT * FROM conversations WHERE type = 'NOTE_TO_SELF' ORDER BY timestamp ASC, id ASC LIMIT 1")
    suspend fun getNoteToSelf(): ConversationEntity?

    @Query("SELECT muted_until FROM conversations WHERE type = 'NOTE_TO_SELF' ORDER BY timestamp ASC, id ASC LIMIT 1")
    fun observeNoteToSelfMutedUntil(): Flow<Long?>

    @Query("SELECT is_hidden FROM conversations WHERE type = 'NOTE_TO_SELF' ORDER BY timestamp ASC, id ASC LIMIT 1")
    fun observeNoteToSelfHidden(): Flow<Boolean?>

    /**
     * Candidate DIRECT conversations whose serialized participants mention [participantId].
     *
     * The LIKE runs over a JSON blob that also holds peer-supplied display names, so a match here
     * is a hint, not proof — a contact who names themselves after somebody's DID would match.
     * Callers must confirm with [com.nyx.nyxchat.data.local.database.mapper.ConversationMapper.hasParticipant],
     * which compares `userId` exactly.
     */
    @Query("SELECT * FROM conversations WHERE type = 'DIRECT' AND participants LIKE '%' || :participantId || '%'")
    suspend fun findDirectConversationCandidates(participantId: String): List<ConversationEntity>

    /**
     * Candidate pairwise conversations - DIRECT or an accepted WHISTLE - whose serialized
     * participants mention [participantId].
     *
     * This is what an incoming `basic/1.0/message` is routed with, and it is why a whistle needs
     * no special case in the messaging layer: once the organisation participant has been rebound
     * to its per-thread DID, thread traffic matches here exactly the way a 1:1 chat does.
     *
     * PENDING whistles are excluded on purpose. Until the accept arrives, the organisation
     * participant still carries the *public* opener DID from the directory, which every whistle to
     * that organisation shares - so a message from it would land in whichever pending whistle
     * matched first. A message from a thread DID before the rebind matches nothing here and is
     * dropped, which is the correct outcome: the handshake has not established that thread yet.
     *
     * As with [findDirectConversationCandidates], the LIKE runs over a JSON blob that also holds
     * peer-supplied display names, so callers must confirm with
     * [com.nyx.nyxchat.data.local.database.mapper.ConversationMapper.hasParticipant].
     */
    @Query(
        """
        SELECT * FROM conversations
        WHERE (type = 'DIRECT' OR (type = 'WHISTLE' AND status != 'PENDING'))
        AND participants LIKE '%' || :participantId || '%'
        """,
    )
    suspend fun findPeerConversationCandidates(participantId: String): List<ConversationEntity>

    /**
     * Candidate WHISTLE conversations in any status whose serialized participants mention
     * [participantId].
     *
     * Used by the whistle handshake itself, which has to reach a conversation that is still
     * PENDING (to rebind it on accept) or already CLOSED (to ignore a repeated close).
     */
    @Query("SELECT * FROM conversations WHERE type = 'WHISTLE' AND participants LIKE '%' || :participantId || '%'")
    suspend fun findWhistleConversationCandidates(participantId: String): List<ConversationEntity>

    /**
     * Candidate conversations of **any** type and status whose serialized participants contain
     * [participantId] as a substring.
     *
     * Used by two checks, both of which rely on it matching every type and status:
     * - before a whistle accept rebinds the organisation onto the DID it arrived from, that DID
     *   must not already belong to anything else on this device. A thread DID that collides with a
     *   contact's pairwise DID or a group member DID would otherwise capture that conversation's
     *   inbound traffic, because messages route by sender DID;
     * - `GroupRepositoryImpl.isDidClaimedElsewhere` refuses an invite's or an accept's group DID
     *   that another conversation already uses.
     *
     * Both callers pass a DID a peer chose, so the match is `instr`, not LIKE: `%` and `_` in the
     * DID are plain characters here, where a LIKE would read them as wildcards and return nearly
     * every row. `_` is legal in a DID (did:peer:2 carries base64url), and so is `%`
     * (percent-encoding). `instr` is also case-sensitive, which a DID comparison is anyway.
     *
     * The participants JSON also carries peer-chosen display names, so a match here is still only
     * a candidate; callers confirm with
     * [com.nyx.nyxchat.data.local.database.mapper.ConversationMapper.hasParticipant].
     */
    @Query("SELECT * FROM conversations WHERE instr(participants, :participantId) > 0")
    suspend fun findAnyConversationCandidates(participantId: String): List<ConversationEntity>

    /**
     * The serialized participants of every conversation except [conversationId], of any type and
     * status.
     *
     * A group roster checks all of its new entries against these in one read
     * (`GroupRepositoryImpl.didsClaimedOutside`) instead of running a candidate query per entry:
     * a roster is built by a peer and can name many DIDs.
     */
    @Query("SELECT participants FROM conversations WHERE id != :conversationId")
    suspend fun getParticipantsOfOtherConversations(conversationId: String): List<String>

    @Query("UPDATE conversations SET name_rev = :rev WHERE id = :conversationId")
    suspend fun setNameRev(conversationId: String, rev: Long)

    /** Records the picture a chat holds: the revision it was set at, and whether there is one. */
    @Query("UPDATE conversations SET avatar_rev = :rev, has_avatar = :has WHERE id = :conversationId")
    suspend fun setAvatarState(conversationId: String, rev: Long, has: Boolean)

    @Query("UPDATE conversations SET share_avatar = :share WHERE id = :conversationId")
    suspend fun setShareAvatar(conversationId: String, share: Boolean)

    /** Starts the revisions of a group's name and picture again, for a new admin whose changes count from their own. */
    @Query("UPDATE conversations SET name_rev = 0, avatar_rev = 0 WHERE id = :conversationId")
    suspend fun resetProfileRevs(conversationId: String)

    /** Sets a group's name and the revision it was set at. */
    @Query("UPDATE conversations SET display_name = :name, name_rev = :rev WHERE id = :conversationId")
    suspend fun setGroupName(conversationId: String, name: String, rev: Long)

    /**
     * Rewrites the participants blob of a conversation.
     *
     * The whistle accept rebinds the organisation participant from the public opener DID to the
     * per-thread DID (`docs/protocols/whistles.md`, "Handshake messages"); everything else about the row stays as it is.
     */
    @Query("UPDATE conversations SET participants = :participants WHERE id = :conversationId")
    suspend fun updateParticipants(conversationId: String, participants: String)

    /**
     * Increment the unread counter in one statement.
     *
     * Incoming-message handlers run concurrently on the IO dispatcher; a read-then-write of the
     * old value loses increments whenever two messages land at once.
     *
     * The mention mark is set by a message that [mentionsUs] and, with older unread messages
     * already there, kept as it was; with none, it starts over.
     */
    @Query(
        "UPDATE conversations SET unread_count = unread_count + 1, " +
            "unread_mention = CASE WHEN unread_count = 0 THEN :mentionsUs ELSE unread_mention OR :mentionsUs END " +
            "WHERE id = :conversationId",
    )
    suspend fun incrementUnreadCount(conversationId: String, mentionsUs: Boolean)

    /** Sets the mention mark of [conversationId], for an edit that names us in a message still unread. */
    @Query("UPDATE conversations SET unread_mention = 1 WHERE id = :conversationId AND unread_count > 0")
    suspend fun markMention(conversationId: String)

    /** Writes the row back as it is, so a list that shows [conversationId] reads again after a message of it was removed. */
    @Query("UPDATE conversations SET timestamp = timestamp WHERE id = :conversationId")
    suspend fun touch(conversationId: String)

    /**
     * The unread messages in the conversations that raise a notification: active, not muted, not
     * hidden, the whistle threads when [whistle] is true and the others when it is false.
     */
    @Query("SELECT COALESCE(SUM(unread_count), 0) FROM conversations WHERE status = 'ACTIVE' AND $SQL_NOT_MUTED AND is_hidden = 0 AND (type = 'WHISTLE') = :whistle")
    suspend fun countUnreadNotifying(whistle: Boolean): Int

    /** Lowers the unread counter by one, never below zero: a received message that was not read is gone. */
    @Query("UPDATE conversations SET unread_count = MAX(unread_count - 1, 0) WHERE id = :conversationId")
    suspend fun decrementUnreadCount(conversationId: String): Int

    /**
     * Adds the unread count and last activity of messages moved in from another conversation, in
     * one statement.
     *
     * [unreadCount] is added to the counter, for the same reason as [incrementUnreadCount]. The
     * timestamp only moves forward: the moved messages may be older than what this conversation
     * already shows, and the chat list is ordered by it.
     */
    @Query(
        """
        UPDATE conversations
        SET unread_count = unread_count + :unreadCount, timestamp = MAX(timestamp, :timestamp)
        WHERE id = :conversationId
        """,
    )
    suspend fun addMovedMessageActivity(conversationId: String, unreadCount: Int, timestamp: Long)

    /**
     * Every conversation the user can actually open and that is not hidden: ACTIVE ones of any type, **whistles in any
     * status**, groups we left, and connections still waiting for the other person's accept.
     *
     * A whistle is deliberately visible before and after it is a live conversation. It is created
     * `PENDING` and stays that way until the organisation picks it up - which
     * `docs/protocols/whistles.md`, "Handshake messages" says may never happen - so hiding PENDING would mean a source
     * hits send and watches their report vanish. It becomes `CLOSED` when either side ends the
     * thread, and the close flow promises the history stays readable; hiding CLOSED would delete
     * that record from view the moment a journalist finishes with it.
     *
     * A group we left is `CLOSED` (`docs/protocols/groups.md`, "Leaving and removal"). Its history stays on the device, so
     * it stays in the list the same way a closed whistle does; hiding it would make leaving look
     * like deleting.
     *
     * A PENDING **direct** conversation is the scanner's side of an invitation the other person has
     * not accepted. It is listed so the user can see the connection is waiting, or that it
     * expired ([com.nyx.nyxchat.domain.model.Conversation.pendingConnectionState]); there is
     * nothing to read in it yet, and its chat takes no message.
     */
    @Query(
        """
        SELECT * FROM conversations
        WHERE is_hidden = 0
        AND (status = 'ACTIVE' OR type = 'WHISTLE' OR (type = 'GROUP' AND status = 'CLOSED')
        OR (type = 'DIRECT' AND status = 'PENDING'))
        ORDER BY is_pinned DESC, timestamp DESC
        """,
    )
    fun getActiveConversations(): Flow<List<ConversationEntity>>

    /**
     * What [getActiveConversations] lists, hidden rows included. Only the screens and jobs that
     * must still find a hidden conversation read it: the chat opened from a notification or the
     * hidden list, and the whistle close at a transfer.
     */
    @Query(
        """
        SELECT * FROM conversations
        WHERE status = 'ACTIVE' OR type = 'WHISTLE' OR (type = 'GROUP' AND status = 'CLOSED')
        OR (type = 'DIRECT' AND status = 'PENDING')
        ORDER BY is_pinned DESC, timestamp DESC
        """,
    )
    fun getActiveConversationsIncludingHidden(): Flow<List<ConversationEntity>>

    /** The hidden conversations of any type and status, pinned first and then by timestamp. */
    @Query("SELECT * FROM conversations WHERE is_hidden = 1 ORDER BY is_pinned DESC, timestamp DESC")
    fun observeHiddenConversations(): Flow<List<ConversationEntity>>

    /** Pins or unpins the conversations in [ids], and only those. */
    @Query("UPDATE conversations SET is_pinned = :pinned WHERE id IN (:ids)")
    suspend fun setPinned(ids: List<String>, pinned: Boolean)

    /** Blocks or unblocks the contact of [id]. */
    @Query("UPDATE conversations SET blocked = :blocked WHERE id = :id")
    suspend fun setBlocked(id: String, blocked: Boolean)

    /** Sets when the mute of the conversations in [ids] ends, and only those; null unmutes. */
    @Query("UPDATE conversations SET muted_until = :mutedUntil WHERE id IN (:ids)")
    suspend fun setMutedUntil(ids: List<String>, mutedUntil: Long?)

    /** Archives or unarchives the conversations in [ids], and only those; an archived one is no longer pinned. */
    @Query("UPDATE conversations SET is_archived = :archived, is_pinned = is_pinned AND NOT :archived WHERE id IN (:ids)")
    suspend fun setArchived(ids: List<String>, archived: Boolean)

    /** The nickname the user gave the contact filed under [id], which is the conversation's own id. */
    @Query("SELECT nickname FROM contacts WHERE id = :id")
    suspend fun nicknameOf(id: String): String?

    /**
     * The newest call of every chat; the chat list previews it beside the last message. Only `calls`
     * is read, so a conversations write does not re-run it; the bare columns of a lone MAX come from
     * the row that holds the maximum.
     */
    @Query(
        """
        SELECT call_id, conversation_id, direction, media, outcome, MAX(created_at) AS created_at, connected_at, ended_at
        FROM calls GROUP BY conversation_id
        """,
    )
    fun observeLatestCalls(): Flow<List<CallEntity>>

    // A repeated pairing folds one chat into another and the row of the folded one goes: the name and the picture the user gave
    // its contact go to the kept one, each only when that one has none
    @Query("UPDATE contacts SET nickname = (SELECT nickname FROM contacts WHERE id = :from) WHERE id = :to AND nickname IS NULL")
    suspend fun moveNickname(from: String, to: String)

    @Query("UPDATE OR IGNORE contact_pictures SET conversation_id = :to WHERE conversation_id = :from")
    suspend fun movePicture(from: String, to: String): Int

    /** What the user put on the contact of the chat [id]: the nickname and the picture's revision. */
    @Query(
        "SELECT (SELECT nickname FROM contacts WHERE id = :id) AS nickname, " +
            "(SELECT rev FROM contact_pictures WHERE conversation_id = :id) AS pictureRev",
    )
    suspend fun localOf(id: String): ContactLocal

    /** Every contact the user has put a name or a picture on, by conversation id. */
    @Query(
        "SELECT chat.id AS id, contacts.nickname AS nickname, contact_pictures.rev AS pictureRev " +
            "FROM (SELECT id FROM contacts WHERE nickname IS NOT NULL UNION SELECT conversation_id FROM contact_pictures) AS chat " +
            "LEFT JOIN contacts ON contacts.id = chat.id LEFT JOIN contact_pictures ON contact_pictures.conversation_id = chat.id",
    )
    fun observeLocals(): Flow<List<ContactLocalRow>>

    /** What each direct chat that is not hidden shows of its contact. */
    @Query(
        "SELECT conversations.id, participants, has_avatar AS hasAvatar, avatar_rev AS avatarRev, contacts.nickname, contact_pictures.rev AS localRev " +
            "FROM conversations LEFT JOIN contacts ON contacts.id = conversations.id " +
            "LEFT JOIN contact_pictures ON contact_pictures.conversation_id = conversations.id WHERE type = 'DIRECT' AND is_hidden = 0",
    )
    fun observeVisibleContactFaces(): Flow<List<ContactFace>>

    /** Every group DID that an invite tied to a contact's pairwise DID, from the invites we sent and the ones we accepted. */
    @Query(
        "SELECT accepter_group_did AS groupDid, invitee_pairwise_did AS pairwiseDid FROM group_invites " +
            "WHERE accepter_group_did IS NOT NULL AND invitee_pairwise_did != '' " +
            "UNION SELECT inviter_group_did AS groupDid, inviter_pairwise_did AS pairwiseDid FROM incoming_group_invites " +
            "WHERE status = 'ACCEPTED' AND inviter_pairwise_did != ''",
    )
    fun observeGroupDidLinks(): Flow<List<GroupDidLink>>

    /** Sets or clears the by-hand unread mark of the conversations in [ids], and only those. */
    @Query("UPDATE conversations SET marked_unread = :marked WHERE id IN (:ids)")
    suspend fun setMarkedUnread(ids: List<String>, marked: Boolean)

    /** Stores the composer's draft of [id] with the message it replies to, or clears it when [text] is null. */
    @Query("UPDATE conversations SET draft_text = :text, draft_reply_to_id = :replyToId, draft_at = :at WHERE id = :id")
    suspend fun setDraft(id: String, text: String?, replyToId: String?, at: Long?)

    /**
     * Hides or reveals the conversations in [ids], and only those. A hidden chat is each device's own, so hiding one also
     * drops, in the same write, the messages of it that wait to be relayed to a linked device; a delete stays.
     */
    @Transaction
    suspend fun setHidden(ids: List<String>, hidden: Boolean) {
        writeHidden(ids, hidden)
        if (hidden) deleteReceivedSyncCopiesIn(ids)
    }

    @Query("UPDATE conversations SET is_hidden = :hidden WHERE id IN (:ids)")
    suspend fun writeHidden(ids: List<String>, hidden: Boolean)

    @Query("DELETE FROM sync_outbox WHERE $SYNC_COPY AND json_extract(item, '$.t') = 'recv' AND json_extract(item, '$.conv') IN (:ids)")
    suspend fun deleteReceivedSyncCopiesIn(ids: List<String>): Int

    /** Brings every hidden conversation back to the lists. */
    @Query("UPDATE conversations SET is_hidden = 0 WHERE is_hidden = 1")
    suspend fun unhideAll()

    /**
     * Update conversation status (PENDING -> ACTIVE when invitation is accepted).
     */
    @Query("UPDATE conversations SET status = :status WHERE id = :conversationId")
    suspend fun updateStatus(conversationId: String, status: String)

    /**
     * Update conversation status with optimistic locking.
     * Only updates if current status matches expectedStatus.
     * Returns number of rows updated (0 if status doesn't match or conversation not found).
     */
    @Query("UPDATE conversations SET status = :newStatus WHERE id = :conversationId AND status = :expectedStatus")
    suspend fun updateStatusIfMatches(
        conversationId: String,
        expectedStatus: String,
        newStatus: String,
    ): Int

    /**
     * Delete a conversation by id.
     *
     * The `messages` foreign key cascades, so the message rows go with it. Group member and
     * invite rows are keyed off the same id but live in other tables — the repository owns that
     * part of the delete.
     */
    @Query("DELETE FROM conversations WHERE id = :conversationId")
    suspend fun deleteConversationById(conversationId: String)

    /**
     * Total unread count over ACTIVE, unmuted, non-whistle conversations, as a stream.
     *
     * This feeds the **Chats** tab badge, and whistles are only ever reachable from the Whistles
     * tab - so counting them would point the user at a tab where the unread message is not. That
     * covers all three whistle states at once: PENDING and CLOSED are excluded by status anyway,
     * and an ACTIVE whistle is excluded by type.
     *
     * Muted conversations are left out so muting a noisy group actually quiets the badge, and so
     * are hidden ones, which add nothing to a count anyone can read. A row the user marked unread
     * by hand counts as one when it has no unread message of its own.
     * `COALESCE` turns `SUM`'s NULL over an empty table into 0, which Room needs to map the column
     * onto a non-null `Int`.
     *
     * A mute that runs out writes nothing, so the badge counts that chat again from the next write to the table.
     */
    @Query(
        """
        SELECT COALESCE(SUM(CASE WHEN unread_count > 0 THEN unread_count WHEN marked_unread = 1 THEN 1 ELSE 0 END), 0)
        FROM conversations
        WHERE status = 'ACTIVE' AND $SQL_NOT_MUTED AND type != 'WHISTLE' AND is_hidden = 0 AND is_archived = 0
        """,
    )
    fun observeUnreadCount(): Flow<Int>

    /**
     * Sets the disappearing-messages setting of [conversationId] to ([secs], [rev]), when it still
     * holds ([expectedSecs], [expectedRev]): the caller compared against what it read, and a setting
     * that moved since is left alone.
     *
     * @return 1 when the setting changed, 0 when it did not.
     */
    @Query(
        "UPDATE conversations SET disappear_secs = :secs, disappear_rev = :rev " +
            "WHERE id = :conversationId AND disappear_secs = :expectedSecs AND disappear_rev = :expectedRev",
    )
    suspend fun updateDisappear(conversationId: String, secs: Int, rev: Long, expectedSecs: Int, expectedRev: Long): Int

    /**
     * Marks [conversationId] verified by [via] at [at], only when it is not verified yet, so a
     * second confirmation keeps the first one's method and time.
     *
     * @return 1 when it was marked, 0 when it was verified already or does not exist.
     */
    @Query("UPDATE conversations SET verified_via = :via, verified_at = :at WHERE id = :conversationId AND verified_via IS NULL")
    suspend fun markVerified(conversationId: String, via: String, at: Long): Int

    /**
     * Forgets how and when the chat was verified.
     *
     * @return 1 when it was cleared, 0 when it was not verified or does not exist.
     */
    @Query("UPDATE conversations SET verified_via = NULL, verified_at = NULL WHERE id = :conversationId AND verified_via IS NOT NULL")
    suspend fun clearVerified(conversationId: String): Int

    /**
     * Removes [conversationId] only while it is still PENDING, so a scan that went ACTIVE meanwhile is kept.
     *
     * @return 1 when it was removed.
     */
    @Query("DELETE FROM conversations WHERE id = :conversationId AND status = 'PENDING'")
    suspend fun deletePendingConversation(conversationId: String): Int

    /**
     * Keeps how the scanner got its code and, when given, the code's nonce on its PENDING row [conversationId].
     *
     * @return 1 when the row is still PENDING and was written, 0 otherwise.
     */
    @Query("UPDATE conversations SET scan_intake = :intake, scan_nonce = :nonce WHERE id = :conversationId AND status = 'PENDING'")
    suspend fun setScan(conversationId: String, intake: String, nonce: String?): Int

    /**
     * The ACTIVE chats and groups with traffic since [since], blocked contacts left out, and the PENDING direct ones made since
     * [askedSince], whose accept may still come; the most recent first.
     */
    @Query(
        "SELECT * FROM conversations WHERE blocked = 0 AND (type IN ('DIRECT', 'GROUP') AND status = 'ACTIVE' AND timestamp >= :since " +
            "OR type = 'DIRECT' AND status = 'PENDING' AND timestamp >= :askedSince) ORDER BY timestamp DESC",
    )
    suspend fun activeSince(since: Long, askedSince: Long): List<ConversationEntity>

    /** Every ACTIVE direct chat, the most recently active first. */
    @Query("SELECT * FROM conversations WHERE type = 'DIRECT' AND status = 'ACTIVE' ORDER BY timestamp DESC")
    suspend fun getActiveDirectConversations(): List<ConversationEntity>

    @Query("UPDATE conversations SET pair_secret = NULL WHERE pair_secret IS NOT NULL")
    suspend fun clearPairSecrets(): Int

    /**
     * The chats a code's recognition tags are made of and matched against: ACTIVE direct, not hidden,
     * holding a pair secret, the most recently active first. A hidden chat stays out, so a scanned
     * code never shows that it exists. [includingBlocked] keeps the chats of blocked contacts, which
     * the scanner still recognises and the owner never tags.
     */
    @Query(
        "SELECT * FROM conversations WHERE type = 'DIRECT' AND status = 'ACTIVE' AND is_hidden = 0 AND pair_secret IS NOT NULL " +
            "AND (:includingBlocked = 1 OR blocked = 0) ORDER BY timestamp DESC",
    )
    suspend fun getKeptDirectConversations(includingBlocked: Boolean): List<ConversationEntity>

    /**
     * The scanner's PENDING row [conversationId] goes ACTIVE, once, takes the chat's [pair] secret and
     * its kept intake and nonce are cleared. In the same statement it is marked verified by [via] at [at] when [shown] (the
     * inviter says the code was never exported) and the code was read with the camera, and was not
     * verified already. SQLite evaluates every assignment against the row as it was, so the
     * condition reads the intake before it is cleared.
     *
     * @return 1 when the row was PENDING and is ACTIVE now, 0 when it was not PENDING or is gone.
     */
    @Query(
        "UPDATE conversations SET status = 'ACTIVE', " +
            "verified_via = CASE WHEN verified_via IS NULL AND :shown = 1 AND scan_intake = 'CAMERA' THEN :via ELSE verified_via END, " +
            "verified_at = CASE WHEN verified_via IS NULL AND :shown = 1 AND scan_intake = 'CAMERA' THEN :at ELSE verified_at END, " +
            "scan_intake = NULL, scan_nonce = NULL, pair_secret = :pair WHERE id = :conversationId AND status = 'PENDING'",
    )
    suspend fun activateScan(conversationId: String, shown: Boolean, via: String, at: Long, pair: String?): Int

    /**
     * The inviter's PENDING row [conversationId] goes ACTIVE, once, and is marked verified by [via]
     * at [at] in the same statement unless it was verified already: the code it answered was never
     * exported.
     *
     * @return 1 when the row was PENDING and is ACTIVE now, 0 otherwise.
     */
    @Query(
        "UPDATE conversations SET status = 'ACTIVE', verified_at = CASE WHEN verified_via IS NULL THEN :at ELSE verified_at END, " +
            "verified_via = COALESCE(verified_via, :via) WHERE id = :conversationId AND status = 'PENDING'",
    )
    suspend fun activateVerified(conversationId: String, via: String, at: Long): Int
}

/** What the user put on the contact of the chat [id]; see [ContactLocal]. */
data class ContactLocalRow(val id: String, val nickname: String?, val pictureRev: Long?) {
    // The user's word for a person
    override fun toString() = "ContactLocalRow"
}

/** These rows by conversation id. */
fun List<ContactLocalRow>.byChat(): Map<String, ContactLocal> = associate { it.id to ContactLocal(it.nickname, it.pictureRev) }

/**
 * What the direct chat [id] shows of its contact: the revision of the picture they set, when the chat holds one, of the one the
 * user gave them, and the nickname.
 */
data class ContactFace(val id: String, val participants: String, val hasAvatar: Boolean, val avatarRev: Long, val nickname: String?, val localRev: Long?) {
    val picture: AvatarRef? get() = AvatarRef.ofContact(id, localRev, hasAvatar, avatarRev)

    // DIDs and names
    override fun toString() = "ContactFace"
}

/** What decides whether the DID of an ACTIVE chat takes a ring; [members] are a group's current ones, 0 for a direct chat. */
data class RingFact(val id: String, val mutedUntil: Long?, val isHidden: Boolean, val members: Int)
