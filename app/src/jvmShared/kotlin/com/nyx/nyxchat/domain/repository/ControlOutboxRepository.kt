package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.chat.EditOutcome
import com.nyx.nyxchat.domain.chat.PinDuration
import com.nyx.nyxchat.domain.chat.ReactionOutcome
import com.nyx.nyxchat.domain.control.PeerFrameFollower
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.Mention

/** What [ControlOutboxRepository.setChatTimer] did. */
enum class TimerChange {
    /** The setting changed, the system line is written and every recipient is owed the frame. */
    CHANGED,

    /** The chat already has this lifetime; nothing was written. */
    UNCHANGED,

    /** The chat cannot carry the setting (a whistle, a note, a closed or pending chat), or the lifetime is out of range. */
    REFUSED,
}

/** What one [ControlOutboxRepository.flush] pass did. */
data class ControlFlushSummary(
    /** Frames the mediator ACKed. */
    val sent: Int,
    /** Rows dropped because they can never be sent (a refusal, a recipient who left, a closed chat, an age past the bound). */
    val dropped: Int,
    /** Rows still owed after the pass. */
    val owed: Int,
)

/**
 * The control frames this device owes its peers, kept in `message_control_outbox` until the
 * mediator ACKs them (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). A `TIMER` row says "recipient R is owed the
 * current state of this chat's timer", a `DELETE` row says "recipient R is owed the delete of
 * this message", a `REACTION` row "R is owed our reaction to this message as it stands" and an
 * `EDIT` row "R is owed the text this message of ours holds now"; the frame is built from what the
 * row names when it goes out, so a reaction changed twice, or a message edited twice, while a
 * recipient was offline costs it one frame with the last value.
 */
interface ControlOutboxRepository : PeerFrameFollower {

    /**
     * Sets the disappearing-messages lifetime of [conversationId] to [secs] (0 is off), as one
     * transaction: the next revision is stored, the system line says we changed it, and one row per
     * recipient is queued. Sending is [flush]'s job.
     */
    suspend fun setChatTimer(conversationId: String, secs: Int): TimerChange

    /**
     * Owes [peerDid] the current timer of each direct chat with it under [ourDid] that has had one
     * set: one `TIMER` row per chat, no system line and no change to the chat. A peer restored
     * from a backup may not hold the setting, and a resend of history carries each older message
     * under its own lifetime, which is not the setting. Sending is [flush]'s job.
     */
    suspend fun owePeerTimer(ourDid: String, peerDid: String)

    /**
     * Stores [name] as our display name under a new revision, renames our own rows in every group,
     * and owes the new name to the peer of every active, unblocked direct chat and to every other
     * member of every active group, in one transaction. Sending is [flush]'s job.
     *
     * @return false when the revision cannot move on and nothing was written.
     */
    suspend fun setDisplayName(name: String): Boolean

    /**
     * Writes the name another device of ours set, everywhere [setDisplayName] writes it, and owes no contact a frame: that
     * device tells them. [rev] is its profile revision, null from an app that sends none. False, and nothing written, when
     * the name held here is newer.
     */
    suspend fun takeDisplayName(name: String, rev: Long?): Boolean

    /** Writes the picture another device of ours set, null for none, under [rev] or the newer one held, and owes no contact a frame. */
    suspend fun takeAvatar(jpeg: ByteArray?, rev: Long)

    /** Our display name as stored now; null when there is no account yet. */
    suspend fun displayName(): String?

    /**
     * Owes [envelope], a group or invite frame that went to a peer root, to its linked device [deviceDid] too, until that device has a
     * session and the frame goes (protocol 8.3: a copy for a member without a session waits). Sending is [flush]'s job.
     */
    suspend fun oweCopy(conversationId: String, deviceDid: String, envelope: String)

    /**
     * Renames the group [groupId] we created to [name] (cleaned as a received name is): the name and
     * its new revision are stored with the system line, and every other member is owed the frame, in
     * one transaction. Sending is [flush]'s job.
     *
     * @return whether the group was renamed: false for a group we did not create, one that is not
     *   active, a blank name and the name it already has.
     */
    suspend fun renameGroup(groupId: String, name: String): Boolean

    /**
     * Sets [jpeg] as our profile picture under a new revision, or removes it when null, and owes it
     * to the peer of every active, unblocked direct chat, in one transaction. Not to a group
     * member as such and not to a whistle. Sending is [flush]'s job.
     *
     * @return false when the revision cannot move on and nothing was written; true when it was
     *   written or there was nothing to change.
     */
    suspend fun setAvatar(jpeg: ByteArray?): Boolean

    /**
     * Turns our picture on or off for the peer of the direct chat [conversationId]. A contact it is
     * turned off for is owed a removal, and one it is turned on for the picture, under a new revision.
     *
     * @return whether it was set.
     */
    suspend fun setShareAvatar(conversationId: String, share: Boolean): Boolean

    /**
     * Sets [jpeg] as the picture of the group [groupId] we created, or removes it when null, with
     * the system line, and owes it to every other member, in one transaction. Sending is [flush]'s job.
     *
     * @return whether it changed: false for a group we did not create, one that is not active, and a picture it already has.
     */
    suspend fun setGroupAvatar(groupId: String, jpeg: ByteArray?): Boolean

    /**
     * Owes the peer of the direct chat [conversationId] our current name, once the chat is active or
     * unblocked, when we have ever changed it. A peer may have scanned a code older than the name.
     * A [handshake] profile goes at once; any other waits behind the next frame to that peer ([releaseBehind]).
     */
    suspend fun owePeerProfile(conversationId: String, handshake: Boolean)

    /**
     * Owes [peerDid] our current name in each direct chat, and in each group, it shares with us under
     * [ourDid], and the group's name where we created it: a peer restored from a backup, or whose
     * ratchet was reset, may not hold them. No system line and no change to the chat.
     */
    suspend fun owePeerProfile(ourDid: String, peerDid: String)

    /**
     * Owes [memberDids], members just added to the group [groupId], its name when we created the
     * group and its name was ever set. Nothing is sent: it may run inside a transaction, so the
     * caller calls [sendGroupInfoNow] once that has committed.
     */
    suspend fun oweGroupInfo(groupId: String, memberDids: List<String>)

    /**
     * Frees the group-info rows [oweGroupInfo] queued for [memberDids] to go with the next pass
     * whatever it finds: a new member is owed the group's picture without a frame to ride behind.
     * A row stays freed until it is sent, refused or moot, so a session that comes later still sends it.
     */
    suspend fun sendGroupInfoNow(groupId: String, memberDids: List<String>)

    /**
     * Owes every other current member of the group [start] names its `gcall-start`, as one waking frame each,
     * built from the body stored with the row. Sending is [flush]'s job. Rows older than a room's life are dropped.
     *
     * @return false when the group is not an active one of ours, and nothing was queued.
     */
    suspend fun startGroupCall(start: GroupCallStart): Boolean

    /** Whether the mediator took the start of [callId] for a member, or may have. Waits for a pass that runs and what was asked meanwhile. */
    suspend fun groupStartLeft(callId: String): Boolean

    /**
     * Owes the members of [groupId] the `gcall-end` of [callId], held behind the next frame to each of them so it
     * never leaves alone. A member whose `gcall-start` has not left yet is owed neither: the start row goes.
     */
    suspend fun endGroupCall(groupId: String, callId: String)

    /**
     * Brings the ring key of our DID in [groupId] in line with its members ([com.nyx.nyxchat.domain.gcall.GroupRingKeyPlan]): makes
     * one when there is none or a DID that holds it is gone, and owes the `gcall-ring-key` to every recipient not sent it yet. The
     * frame is held behind the next one to its recipient.
     *
     * @param among the groups this pass reconciles: the raise of the key's number, where one is due, goes to one of them at most.
     * @return whether the key changed, so our DID has to be advertised again.
     */
    suspend fun reconcileGroupRingKey(groupId: String, among: List<String> = listOf(groupId)): Boolean

    /**
     * Taps [emoji] on the message [messageId] (a local id): our reaction to it becomes [emoji], or
     * is removed when it already was, so a person holds at most one. The reaction row is written
     * and one `REACTION` row per recipient is queued in one transaction, which runs to the end even
     * when the caller is cancelled. Sending is [flush]'s job.
     */
    suspend fun react(messageId: String, emoji: String): ReactionOutcome

    /**
     * Pins the message [messageId] (a local id) for [duration], or unpins it when [duration] is null,
     * as one transaction that runs to the end even when the caller is cancelled: the pin is written,
     * the chat's line is added for a pin and one `PIN` row per recipient is queued. Sending is
     * [flush]'s job.
     *
     * @return whether anything changed: false when the message cannot be pinned (see `PinRules`), or is not pinned to unpin.
     */
    suspend fun setPin(messageId: String, duration: PinDuration?): Boolean

    /**
     * Replaces the text of our message [messageId] (a local id) with [text], and its link preview
     * with [linkPreview] (null for none; a preview whose url is not in [text] is dropped) and its
     * mentions with [mentions] (kept in a group only, and none when they do not fit [text]), in one
     * transaction that runs to the end even when the caller is cancelled: the row, the quotes of it
     * and the "edited" mark change, the counter moves on, and one `EDIT` row per recipient is
     * queued. The packed copy of the old text in Navia's store goes after the commit. The message's
     * status, time, unread state and lifetime stay as they are. Sending is [flush]'s job.
     */
    suspend fun editMessage(messageId: String, text: String, linkPreview: LinkPreview?, mentions: List<Mention> = emptyList()): EditOutcome

    /**
     * Sends what is owed. One pass at a time: a call while another runs returns at once. A row that
     * fails does not end the pass; a connection that is gone, a rate limit or a locked app does.
     *
     * A row of a chat whose DID of ours is held ([com.nyx.nyxchat.domain.whistle.MailboxHold]) is left out, unless [cause] names
     * that chat or a frame of the chat has just gone ([com.nyx.nyxchat.domain.control.PeerFrameFollower]).
     */
    suspend fun flush(cause: FlushCause? = null): ControlFlushSummary

    /**
     * Sends what was owed from the mailbox [ourDid] by [queuedBy], when its link came up, and nothing of a chat that speaks
     * from another DID. The link is not dialled.
     */
    suspend fun flushFrom(ourDid: String, queuedBy: Long): ControlFlushSummary

    /**
     * A ratchet session with [peerDid] arrived on [ourDid]. From a held mailbox, what waited for it goes on that mailbox's
     * link while the link is up; nothing is dialled and no other chat is written.
     */
    suspend fun flushSession(ourDid: String, peerDid: String): ControlFlushSummary

    /** The `devices` row owed to [recipient] in [conversationId] is sent at once, not behind the next frame to it. */
    suspend fun releaseDevices(conversationId: String, recipient: String)

    /**
     * [releaseDevices] for every `devices` row queued in [conversationId], and for no other row. The recipients of those still
     * queued after the pass, as the rows address them; empty when all of them went.
     */
    suspend fun releaseDevicesOf(conversationId: String): List<String>
}

/** Something the person did in one chat, whose frames may leave at once and dial that chat's link; no other held chat's do. */
sealed interface FlushCause {
    class Chat(val conversationId: String) : FlushCause

    /** In the chat of the message [messageId], a local id. */
    class Message(val messageId: String) : FlushCause

    /** A chat that is gone was deleted for everyone: its `chat-delete` is owed from [ourDid]. */
    class ChatDeleted(val ourDid: String) : FlushCause
}
