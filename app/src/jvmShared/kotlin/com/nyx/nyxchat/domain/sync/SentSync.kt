package com.nyx.nyxchat.domain.sync

/**
 * What the send routes and the use cases tell the sync outbox: a message of ours went out, a chat or
 * a setting changed, or a trigger came that lets the owed items leave. An account of one device has
 * nothing to sync, so [None] and the real outbox both do nothing for it.
 */
interface SentSync {

    /** [envelope], a DIDComm document of [conversationId], was ACKed by the mediator for the first time; [createdAt] stamps it when the document has no time. */
    suspend fun sent(conversationId: String, envelope: String, createdAt: Long)

    /** A user frame went out or the connection came up: every owed item may leave now. */
    suspend fun flush()

    /** A user frame that is not a send went out (a receipt, a reaction, a control frame): the owed items may leave behind it where that links no chats. */
    suspend fun userFrame()

    /** [conversationId] was read up to [until]. The item waits for a frame to leave behind. */
    suspend fun read(conversationId: String, until: Long)

    /** The mute, pin, archive, block or nickname of each of [conversationIds] changed. */
    suspend fun conversationsChanged(conversationIds: List<String>)

    /** The wire ids of the messages [messageIds] of [conversationId], read before a delete takes the rows away. */
    suspend fun wireIdsOf(conversationId: String, messageIds: List<String>): List<String>

    /** The messages [wireIds] of [conversationId] were deleted on this device only. */
    suspend fun localDelete(conversationId: String, wireIds: List<String>)

    /** The account's name or privacy level changed on this device: [name] or [level] is the new one, null for the one that did not. */
    suspend fun settingsChanged(name: String? = null, level: String? = null)

    /** [conversationId] was deleted on this device: the other devices delete it too. */
    suspend fun chatDeleted(conversationId: String)

    /** [conversationId] goes on with two new DIDs after a new invite: the other devices are told of the chat again. */
    suspend fun chatMended(conversationId: String)

    /**
     * We removed [memberDid] from our group [groupId]: the other devices remove the member too. Called in the transaction of the removal,
     * which fails with this, and sends nothing: [flushChat] does. [heard] is the removal of another device this one carried out; only the
     * main device passes it on, since the linked ones have a pair with nobody else.
     */
    suspend fun memberRemoved(groupId: String, memberDid: String, heard: HeardAction? = null)

    /** We left [groupId], asking the members to [erase] what we wrote or not: the other devices leave it too. Called as [memberRemoved] is. */
    suspend fun groupLeft(groupId: String, erase: Boolean, heard: HeardAction? = null)

    /** Sends what [memberRemoved] and [groupLeft] queued in [conversationId]. */
    suspend fun flushChat(conversationId: String)

    object None : SentSync {
        override suspend fun sent(conversationId: String, envelope: String, createdAt: Long) = Unit
        override suspend fun flush() = Unit
        override suspend fun userFrame() = Unit
        override suspend fun read(conversationId: String, until: Long) = Unit
        override suspend fun conversationsChanged(conversationIds: List<String>) = Unit
        override suspend fun wireIdsOf(conversationId: String, messageIds: List<String>): List<String> = emptyList()
        override suspend fun localDelete(conversationId: String, wireIds: List<String>) = Unit
        override suspend fun settingsChanged(name: String?, level: String?) = Unit
        override suspend fun chatDeleted(conversationId: String) = Unit
        override suspend fun chatMended(conversationId: String) = Unit
        override suspend fun memberRemoved(groupId: String, memberDid: String, heard: HeardAction?) = Unit
        override suspend fun groupLeft(groupId: String, erase: Boolean, heard: HeardAction?) = Unit
        override suspend fun flushChat(conversationId: String) = Unit
    }
}

/** What another device of ours did, as its `sent` item carries it: the [id] of the frame and when it was [at]. */
data class HeardAction(val id: String, val at: Long)
