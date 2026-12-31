package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.MessageEditFrame
import com.nyx.nyxchat.domain.control.PinFrame
import com.nyx.nyxchat.domain.control.ProfileAvatar
import com.nyx.nyxchat.domain.control.ProfileName
import com.nyx.nyxchat.domain.control.ReactionFrame

/** What the receiver did with a control frame. */
enum class ControlOutcome {
    /** The frame changed a row. */
    APPLIED,

    /** The target has not arrived: the op waits, and applies when it is stored. */
    PARKED,

    /** The frame changed nothing: a replay, an older counter, a refused target, a tombstoned or deleted message. */
    IGNORED,
}

/**
 * The receive side of the `chat-timer`, `reaction`, `pin`, `message-edit`, `profile` and `group-info` frames
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Each call is one database transaction and nothing else: no
 * notification, hint, receipt, unread or conversation-timestamp change. A database failure throws,
 * so the inbound journal keeps the frame and runs it again; a frame that is simply not applicable
 * returns [ControlOutcome.IGNORED].
 *
 * The caller has resolved the conversation from the frame's proven sender and checked it is a
 * direct or group one that the sender belongs to ([com.nyx.nyxchat.domain.control.ControlFrameSender]).
 */
interface MessageControlRepository {

    /**
     * Adopts [timer] from [byDid] as the setting of [conversationId] when it supersedes the stored
     * one, and writes the system line, in one transaction.
     *
     * @param receivedAt when the frame reached the mediator, which the system line is drawn at; null
     *   draws it at the local clock
     * @return whether the setting changed.
     */
    suspend fun applyChatTimer(conversationId: String, byDid: String, timer: ChatTimer, receivedAt: Long? = null): Boolean

    /**
     * Adopts [name] as the name of [peerDid] in the direct chat [conversationId] when its revision
     * is above the stored one: the chat's participant, the contact and the revision change, and a
     * system line says so when the name is not the one held, in one transaction. The contact's
     * nickname is not touched.
     *
     * @param receivedAt when the frame reached the mediator, which the system line is drawn at; null
     *   draws it at the local clock
     * @return whether the name was newer.
     */
    suspend fun applyPeerName(conversationId: String, peerDid: String, name: ProfileName, receivedAt: Long? = null): Boolean

    /**
     * Adopts [name] as the name of the group member [memberDid] when its revision is above the
     * stored one, in the member table and in the conversation's participant list. No system line.
     *
     * @return whether the name was newer.
     */
    suspend fun applyMemberName(groupId: String, memberDid: String, name: ProfileName): Boolean

    /**
     * Adopts [name] as the name of the group [groupId] when [byDid] is its creator and the revision
     * is above the stored one, with a system line when the name changed, in one transaction.
     *
     * @return whether the name was adopted.
     */
    suspend fun applyGroupName(groupId: String, byDid: String, name: ProfileName, receivedAt: Long? = null): Boolean

    /** Whether our row of [groupId] records its creator yet; until it does no `group-info` frame can be checked. */
    suspend fun hasGroupCreator(groupId: String): Boolean

    /**
     * Adopts [avatar] as the picture of the direct chat [conversationId], or removes it when it
     * carries no bytes, when the revision is above the stored one, in one transaction.
     *
     * @return whether it was adopted.
     */
    suspend fun applyPeerAvatar(conversationId: String, avatar: ProfileAvatar): Boolean

    /**
     * Adopts [avatar] as the picture of the group [groupId] when [byDid] is its creator and the
     * revision is above the stored one, with a system line, in one transaction.
     *
     * @return whether it was adopted.
     */
    suspend fun applyGroupAvatar(groupId: String, byDid: String, avatar: ProfileAvatar, receivedAt: Long? = null): Boolean

    /**
     * Sets [reactorDid]'s reaction to the message [frame] names, or parks the op when it is not
     * stored. [payload] is the frame body, kept by a parked op.
     */
    suspend fun applyReaction(conversationId: String, reactorDid: String, frame: ReactionFrame, payload: String): ControlOutcome

    /** Whether a reaction of someone else to a message of ours, in a chat that notifies, was set after [since]. */
    suspend fun hasReactionsToOurMessagesSince(since: Long): Boolean

    /**
     * Edits the message [authorDid] sent as [MessageEditFrame.id], or parks the op when it is not
     * stored. [payload] is the frame body, kept by a parked op.
     */
    suspend fun applyEdit(conversationId: String, authorDid: String, frame: MessageEditFrame, payload: String): ControlOutcome

    /**
     * Pins or unpins the message [frame] names for [actorDid], or parks the op when it is not
     * stored. [payload] is the frame body, kept by a parked op.
     */
    suspend fun applyPin(conversationId: String, actorDid: String, frame: PinFrame, payload: String): ControlOutcome

    /** Applies what is parked for messages that are stored by now: a history that was filed brings messages that never arrived one by one. */
    suspend fun applyParked()

    /**
     * Removes the parked ops older than their retention and the tombstones past their `purge_at`.
     *
     * @return how many rows went.
     */
    suspend fun pruneExpired(): Int

    /**
     * The peer of the direct chat [conversationId] restored its device and pinned a new identity key:
     * a system line says so and the chat is no longer verified, in one transaction.
     */
    suspend fun applyDeviceRestored(conversationId: String)
}
