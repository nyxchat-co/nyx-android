package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView

/** What a group call asks of the mediator: a room, and a seat in it. */
interface GroupCallGatePort {
    /**
     * Opens the room [room] for [ourDid] with [roomAuth], the verifier of its join token. A starter with no `room`
     * token to spend is [GroupCallFailure.NEEDS_SUBSCRIPTION].
     */
    suspend fun open(ourDid: String, room: String, roomAuth: String): GroupCallOpenResult

    /** Asks for a seat in [room] under the pseudonym [pid], proving knowledge of the secret with [auth], after [failed] requests of this call in a row. */
    suspend fun join(room: String, auth: String, pid: String, failed: Int): GroupCallJoinResult

    /** How many are in [room] now, with the same proof and no pseudonym. A [patient] one has the time of a join and leaves a way that gave no answer. */
    suspend fun peek(room: String, auth: String, patient: Boolean): GroupCallPeek = GroupCallPeek(null)

    /** One more party asks about [room]: what the route keeps apart for it stays until every party called [release]. */
    fun hold(room: String) = Unit

    /** A party that called [hold] asks nothing more about [room]; the last one gives back what the route kept apart for it. */
    fun release(room: String) = Unit
}

/** What the media layer tells the call: the room, the people in it and what arrived on its data channel. */
sealed interface GroupCallMediaEvent {
    data object Connected : GroupCallMediaEvent

    data object Reconnecting : GroupCallMediaEvent

    data object Reconnected : GroupCallMediaEvent

    /** The room is gone from under the call; [failure] is [GroupCallFailure.MEDIA] when the relay guard failed. */
    data class Dropped(val failure: GroupCallFailure) : GroupCallMediaEvent

    /** [pid] is in the room; [existing] when it was there before this device connected. */
    data class RemotePresent(val pid: String, val existing: Boolean) : GroupCallMediaEvent

    data class RemoteLeft(val pid: String) : GroupCallMediaEvent

    /** A message of [pid] on the data channel, as it came: the raw ratchet ciphertext. */
    class Data(val pid: String, val payload: ByteArray) : GroupCallMediaEvent

    data class Speakers(val pids: Set<String>) : GroupCallMediaEvent

    data class RemoteState(val pid: String, val muted: Boolean? = null, val camera: Boolean? = null) : GroupCallMediaEvent

    /** Frames of [pid] cannot be opened: a key is missing or wrong. */
    data class FrameFailure(val pid: String, val failing: Boolean) : GroupCallMediaEvent

    /** [pid] started or stopped publishing its screen. */
    data class RemoteScreen(val pid: String, val sharing: Boolean) : GroupCallMediaEvent

    /** The screen this device shares ended on its own: the window closed, or the capture failed. */
    data object ScreenShareEnded : GroupCallMediaEvent
}

/** The sender keys of the media layer: raw material set by participant pseudonym, at a key index. */
interface GroupCallFrameKeys {
    fun setKey(pid: String, material: ByteArray, index: Int = 0)

    /** Ratchets the key of [pid] one step in the cryptor, and returns the new material; null when there is none. */
    fun ratchet(pid: String, index: Int = 0): ByteArray?

    /** Overwrites the key of [pid] with random bytes and forgets it, so what [pid] held opens nothing, even under a pseudonym it comes back with. */
    fun dropKey(pid: String)
}

/** The room as a port: the one place the media library is known, so it can be replaced without touching keys, signalling or screens. */
interface GroupCallMediaPort {
    val events: kotlinx.coroutines.flow.Flow<GroupCallMediaEvent>

    val frameKeys: GroupCallFrameKeys

    /** Connects to the SFU of [grant] as [pid], with the call's frame keys ratcheting under [ratchetSalt] (the call id). Throws nothing: the outcome is an event.
     * [confirmed] says, at any moment, whether the person agreed to show this device's address for this call and the call still lasts. */
    suspend fun connect(grant: GroupCallGrant, pid: String, ratchetSalt: ByteArray, confirmed: () -> Boolean)

    suspend fun disconnect()

    fun setMicrophone(enabled: Boolean)

    fun setCamera(enabled: Boolean)

    fun flipCamera()

    /**
     * Publishes the screen or window [sourceId] as the room's one screen track, or stops publishing it for null; false when it did not
     * start. A device that cannot capture a screen answers false.
     */
    suspend fun setScreenShare(sourceId: String?): Boolean = false

    /** Sends [payload] on the reliable data channel to [pid] only; false when it did not go. */
    suspend fun sendData(pid: String, payload: ByteArray): Boolean

    /** The pseudonyms in the room now, other than ours. */
    fun participants(): Set<String>

    /** Subscribes to the video of [visible] pseudonyms, [focused] in the high layer and the rest in the low one; audio is always on. */
    fun showVideoOf(visible: Set<String>, focused: String?)
}

/** What a group call asks of the person's chats: who is in the group, and what a pair's ratchet seals and opens. */
interface GroupCallPairCipher {
    /** The ciphertext of [plaintext] from [ourDid] to [peerDid], or null when the pair has no session. */
    suspend fun seal(ourDid: String, peerDid: String, plaintext: ByteArray): ByteArray?

    /**
     * The plaintext of [ciphertext], or null; it never asks for a reset. A plaintext [accept] refuses changes nothing: the check
     * runs in the same write as the opening, so a session made by a refused message is not kept. A session the first message of a
     * peer makes here is held: nothing is announced or sent to the pair until [releaseHeld] releases it, as what is owed to it
     * would leave while its seat is new in the room, and tell the mediator whose seat it is.
     */
    suspend fun open(ourDid: String, peerDid: String, ciphertext: ByteArray, accept: (ByteArray) -> Boolean): ByteArray?

    /** A call is on: what is held stays held however long it lasts. */
    fun keepHeld() = Unit

    /** The call is over: each held pair is released after a random wait, or with the next frame from it. Returns once all are. */
    suspend fun releaseHeld() = Unit
}

/** The pictures of a group call, for its screen. */
interface GroupCallVideo {
    /** A view that draws the participant [pid], or ourselves when [pid] is null, until [release]. */
    fun createView(context: PlatformContext, pid: String?): PlatformView

    fun release(view: PlatformView)

    /** A view that draws the screen [pid] shares, until [release]. */
    fun createScreenView(context: PlatformContext, pid: String): PlatformView
}
