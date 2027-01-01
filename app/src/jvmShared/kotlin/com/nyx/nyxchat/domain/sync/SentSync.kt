package com.nyx.nyxchat.domain.sync

/**
 * What the send routes and the use cases tell the sync outbox: a message of ours went out, a chat or
 * a setting changed, or a trigger came that lets the owed items leave. An account of one device has
 * nothing to sync, so [None] and the real outbox both do nothing for it.
 */
interface SentSync {

    /**
     * [envelope], a DIDComm document of [conversationId], was ACKed by the mediator for the first time; [createdAt] stamps it when the
     * document has no time. [sentAt] is when a message left this device, null for a frame that carries no lifetime of its own.
     */
    suspend fun sent(conversationId: String, envelope: String, createdAt: Long, sentAt: Long? = null)

    /** A user frame went out or the connection came up: every owed item may leave now. */
    suspend fun flush()

    /** A user frame that is not a send went out (a receipt, a reaction, a control frame): the owed items may leave behind it where that links no chats. */
    suspend fun userFrame()

    /** A frame of a link pair was taken. Where it arrived on a mailbox, what that pair owes leaves on it, and on no other. */
    suspend fun linkPairHeard() = Unit

    /**
     * The link of our mailbox [did] came up: the items that go out from it and were queued by [queuedBy] leave on it, and nothing dials.
     * A report of a linked device's keys goes only with [reports], on a link-up the sweep dialled and no wake caused.
     */
    suspend fun fromMailbox(did: String, queuedBy: Long, reports: Boolean = false)

    /** A session arrived between our held mailbox [ourDid] and [peerDid]: what waits for a device of ours that [peerDid] is leaves on it. */
    suspend fun sessionReady(ourDid: String, peerDid: String) = Unit

    /** [conversationId] was read up to [until]; [wireIds] are the messages just marked, as far as they are known, the newest last. The item waits for a frame to leave behind. */
    suspend fun read(conversationId: String, until: Long, wireIds: List<String> = emptyList())

    /**
     * The mute, pin, archive, block or nickname of each of [conversationIds] changed. [unread] is given when the person just
     * marked them unread or took the mark off, [shareAvatar] false when they just switched our picture off for them.
     */
    suspend fun conversationsChanged(conversationIds: List<String>, unread: Boolean? = null, shareAvatar: Boolean? = null)

    /** Our profile picture ([conversationId] null), or the one we chose for the contact of [conversationId], changed or went. */
    suspend fun pictureChanged(conversationId: String?)

    /** The wire ids of the messages [messageIds] of [conversationId], read before a delete takes the rows away. */
    suspend fun wireIdsOf(conversationId: String, messageIds: List<String>): List<String>

    /** The messages [wireIds] of [conversationId] were deleted on this device only. */
    suspend fun localDelete(conversationId: String, wireIds: List<String>)

    /**
     * The account's name or privacy level changed on this device: [name] or [level] is the new one, null for the one that did not.
     * Returns the rev of the `settings` item queued for it, null when none was.
     */
    suspend fun settingsChanged(name: String? = null, level: String? = null): Long?

    /**
     * [level] as this main device tells it by itself, with no change of the person's behind it: under one above the rev held and not the
     * clock, so it outranks no change a linked device made that has yet to arrive. The rev, or null when nothing was queued.
     */
    suspend fun levelByItself(level: String): Long? = null

    /** The level last queued for the account's other devices, or null when none was. */
    suspend fun toldLevel(): String? = null

    /** [conversationId] was deleted on this device: the other devices delete it too. */
    suspend fun chatDeleted(conversationId: String)

    /**
     * Called before the rows of a chat deleted for everyone go. At Maximum the chat's mailbox route goes with them, so the
     * other devices are told now, as part of the person's act; elsewhere [chatDeleted] tells them.
     */
    suspend fun chatDeleting(conversationId: String)

    /**
     * We removed [memberDid] from our group [groupId]: the other devices remove the member too. Called in the transaction of the removal,
     * which fails with this, and sends nothing: [flushChat] does. [heard] is the removal of another device this one carried out; only the
     * main device passes it on, since the linked ones have a pair with nobody else.
     */
    suspend fun memberRemoved(groupId: String, memberDid: String, heard: HeardAction? = null)

    /** We left [groupId], asking the members to [erase] what we wrote or not: the other devices leave it too. Called as [memberRemoved] is. */
    suspend fun groupLeft(groupId: String, erase: Boolean, heard: HeardAction? = null)

    /**
     * We are about to leave [groupId]. Where the items of a chat travel on the chat's own mailbox, the leave closes it: the other devices
     * are told now, and [groupLeft] then only drops what did not go. Does nothing at the other levels.
     */
    suspend fun leaving(groupId: String, erase: Boolean, heard: HeardAction? = null, successor: String? = null)

    /** The leaves the other devices are still to be told of. One of a group we are still in was cut off between [leaving] and the leave itself. */
    suspend fun queuedLeaves(): List<QueuedLeave>

    /**
     * The turn of [conversationId] in an act on several chats ([com.nyx.nyxchat.domain.whistle.ChatSpacing]): what was
     * stored for our other devices, a delete or a leave, goes now, and its mailbox is dialled for it.
     */
    suspend fun actSent(conversationId: String) = Unit

    /**
     * A direct chat was asked for or went active here, or a group was made or joined, and its rows are committed. The other devices are told of
     * it a moment later. Where the chats have mailboxes of their own the item only waits for the link pair's own turn: a frame there right
     * after a new mailbox would tie the two.
     */
    suspend fun chatMade() = Unit

    /**
     * The direct chat [conversationId] ended here and no peer is told: it waited for the other person, or it was a second chat with a
     * contact, and [moved] says that messages of it went to the chat that stays. The computers that were told of it delete it, but not one
     * they may hold messages in that would go with it. Called in the transaction that takes the rows, and sends nothing in it.
     */
    suspend fun chatEnded(conversationId: String, moved: Boolean = false) = Unit

    /** We joined [groupId], maybe not for the first time: the other devices are told of it as of a new chat, whatever they were told before. Called in the transaction of the join. */
    suspend fun joined(groupId: String)

    /** Our member list [envelope] of [groupId] reached a member. Queues it for the linked devices, which are no members to be sent one; only the main device does. */
    suspend fun rosterSent(groupId: String, envelope: String)

    /** Sends what [memberRemoved], [groupLeft] and [rosterSent] queued in [conversationId]. */
    suspend fun flushChat(conversationId: String)

    object None : SentSync {
        override suspend fun sent(conversationId: String, envelope: String, createdAt: Long, sentAt: Long?) = Unit
        override suspend fun flush() = Unit
        override suspend fun userFrame() = Unit
        override suspend fun fromMailbox(did: String, queuedBy: Long, reports: Boolean) = Unit
        override suspend fun read(conversationId: String, until: Long, wireIds: List<String>) = Unit
        override suspend fun conversationsChanged(conversationIds: List<String>, unread: Boolean?, shareAvatar: Boolean?) = Unit
        override suspend fun pictureChanged(conversationId: String?) = Unit
        override suspend fun wireIdsOf(conversationId: String, messageIds: List<String>): List<String> = emptyList()
        override suspend fun localDelete(conversationId: String, wireIds: List<String>) = Unit
        override suspend fun settingsChanged(name: String?, level: String?): Long? = null
        override suspend fun chatDeleted(conversationId: String) = Unit
        override suspend fun chatDeleting(conversationId: String) = Unit
        override suspend fun memberRemoved(groupId: String, memberDid: String, heard: HeardAction?) = Unit
        override suspend fun groupLeft(groupId: String, erase: Boolean, heard: HeardAction?) = Unit
        override suspend fun leaving(groupId: String, erase: Boolean, heard: HeardAction?, successor: String?) = Unit
        override suspend fun queuedLeaves(): List<QueuedLeave> = emptyList()
        override suspend fun joined(groupId: String) = Unit
        override suspend fun rosterSent(groupId: String, envelope: String) = Unit
        override suspend fun flushChat(conversationId: String) = Unit
    }
}

/** What another device of ours did, as its `sent` item carries it: the [id] of the frame and when it was [at]. */
data class HeardAction(val id: String, val at: Long)

/**
 * A leave of [groupId] made here [at] that is queued for the other devices; [erase] is what it asks the members, and [successor]
 * is the member it was to hand the group to.
 */
data class QueuedLeave(val groupId: String, val erase: Boolean, val at: Long, val successor: String? = null)
