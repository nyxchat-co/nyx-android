package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.domain.sync.SyncItem
import org.json.JSONObject

/** A level another device is at could not be taken over here. */
class LevelNotTaken : Exception("level not taken over")

/** What this device holds of the state `sync` carries: read for the items it sends, written by the ones it takes. */
interface SyncStore {

    /** The chat state of [conversationId] as an item with rev 0, or null when there is no such chat. */
    suspend fun conversationState(conversationId: String): SyncItem.Conv?

    /** Takes the mute, pin, archive, block and nickname of [item] over, with the effects the local change has. False when there is no such chat. */
    suspend fun applyConv(item: SyncItem.Conv): Boolean

    /** Stops our picture going to the contact of [conversationId], with no frame to them. False when it is no direct chat here. */
    suspend fun stopSharingAvatar(conversationId: String): Boolean

    /**
     * Clears the by-hand unread mark of the chat and marks what others sent up to [until] read, and the messages [wireIds] whatever
     * their time, with the disappearing timers started at [until]. [wireIds] is null from an app that does not name them.
     * False when there is no such chat.
     */
    suspend fun markRead(conversationId: String, until: Long, wireIds: List<String>?): Boolean

    /** Removes the messages [wireIds] of [conversationId] from this device only. False when there is no such chat. */
    suspend fun deleteLocal(conversationId: String, wireIds: List<String>): Boolean

    /** The wire ids of the messages [messageIds] of [conversationId]: what another device knows them by. */
    suspend fun wireIdsOf(conversationId: String, messageIds: List<String>): List<String>

    /** The DID this device speaks as in [conversationId], which its own messages are filed under; null when there is no such chat. */
    suspend fun ourDid(conversationId: String): String?

    /** Whether [conversationId] is the note-to-self conversation of this device. */
    suspend fun isNote(conversationId: String): Boolean

    /** Whether [conversationId] is a whistle thread, which no other device is told of. */
    suspend fun isWhistle(conversationId: String): Boolean

    /** The account's name as it is stored here, or null when there is none. */
    suspend fun displayName(): String?

    /** The profile revision of [displayName], null while it has none. */
    suspend fun nameRev(): Long?

    /** Stores the [name] another device gave the account, with no frame to anyone. False when the one held here is newer. */
    suspend fun setDisplayName(name: String, rev: Long?): Boolean

    /**
     * Our picture ([conversationId] null) or the one we chose for that contact as it is now, under the lowest rev it may go
     * with; null for a chat that takes none.
     */
    suspend fun pictureOf(conversationId: String?): SyncItem.Picture?

    /**
     * Takes the picture of [item] over, made anew here. The item as it was stored, or null when nothing was. [claim] is asked
     * where it is written, and false leaves it unwritten; [keptHere] is called when one saved or removed here meanwhile stays.
     * [written] gets the stored item in the transaction that writes it, so what it queues is there exactly when the picture is.
     */
    suspend fun applyPicture(item: SyncItem.Picture, claim: suspend () -> Boolean = { true }, keptHere: () -> Unit = {}, written: suspend (SyncItem.Picture) -> Unit = {}): SyncItem.Picture?

    /** The level in force here, as a `settings` item names it. */
    fun levelInForce(): String?

    /** Takes [item]'s level over, only when it is higher than ours. Its name goes through [setDisplayName]. */
    suspend fun applySettings(item: SyncItem.Settings)

    /** The level the main device told in a `settings` item, under its [rev]: kept, and taken over when it is higher than ours, unless a newer one is held. */
    suspend fun takeMainLevel(level: String, rev: Long)

    /** Queues the level in force for the linked devices, which are otherwise not told of it. */
    suspend fun tellLevel()

    /** Files [inner], a message the other device sent in [conversationId], as ours through the inbound handler of its type: no unread, no notification, no receipt. False when no handler takes its type. [sentAt] is when it left that device, where it said. */
    suspend fun storeSent(conversationId: String, inner: JSONObject, sentAt: Long? = null): Boolean

    /**
     * Hands [inner], a message from [from] that a stale sender did not fan out to this device, to the inbound handler of its
     * type; a type no handler takes is dropped. One received long ago notifies nobody, and a group call that started long ago
     * is not handed over. Returns the chat that got a message late and did not have it, else null ([tellOfLate]).
     */
    suspend fun deliverReceived(conversationId: String, from: String, receivedAt: Long, inner: JSONObject): String?

    /** After a frame: one quiet notice for the chats [conversations] that got messages late, at most one a chat in a while. */
    suspend fun tellOfLate(conversations: Set<String>)
}
