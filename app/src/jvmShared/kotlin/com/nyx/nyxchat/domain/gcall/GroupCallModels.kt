package com.nyx.nyxchat.domain.gcall

/** The media a group call is started with: audio only, or audio and video. */
enum class GroupCallMedia(val wire: String) {
    AUDIO("audio"),
    VIDEO("video"),
}

/** Where a group call stands for the group chat: still open, or over. */
enum class GroupCallStatus { LIVE, ENDED }

/**
 * One group call as this device knows it (`docs/protocols/group-calls.md`). [secret] is the 32 random bytes
 * every key of the call comes from; it is blanked, to null, when the call ends or after [GroupCallRules.ROOM_LIFETIME_MS].
 *
 * @property starterDid the group DID the starter spoke as; our own DID for a call we started
 * @property receivedAtMs when the start reached this device, by this device's clock
 */
class GroupCall(
    val callId: String,
    val groupId: String,
    val starterDid: String,
    val media: GroupCallMedia,
    val status: GroupCallStatus,
    val secret: ByteArray?,
    val startedAtMs: Long,
    val receivedAtMs: Long,
    val endedAtMs: Long?,
    val ownStart: Boolean,
    val joinedAtMs: Long?,
) {
    // The secret opens the room
    override fun toString(): String = "GroupCall(media=$media, status=$status, own=$ownStart)"
}

/** What the person tapped to join a call. */
enum class GroupCallOrigin {
    /** A tap on a call button, which asked for a call: when nobody is in the one it joined, a new one starts in its place. */
    CALL_BUTTON,

    /** Join on the strip or on the call's row. */
    STRIP,

    RING,
}

/**
 * The call [callId] the person asked to join; [video] when their own tap was on the video button, the only case that joins with the camera
 * on, and [confirmed] when they confirmed the IP warning for this call already.
 */
data class GroupCallJoin(val callId: String, val origin: GroupCallOrigin, val video: Boolean = false, val confirmed: Boolean = false)

/** The members of a `gcall-start`. */
class GroupCallStart(val groupId: String, val callId: String, val secret: ByteArray, val media: GroupCallMedia) {
    override fun toString(): String = "GroupCallStart(media=$media)"
}

/**
 * What a peek of a room found: how many are in it, or null when that is unknown, and how long the server asked to wait before the next
 * one. [notFound] is the mediator's own word that it holds no such room, which only a ring, an end and the lower of two starts go by.
 */
class GroupCallPeek(val count: Int?, val retryAfterMs: Long? = null, val notFound: Boolean = false)

/** The members of a `gcall-end`. */
class GroupCallEnd(val groupId: String, val callId: String)

/**
 * A `gcall-ring` as the call lane delivered it: from the ringing member's DID to our group DID, [ageMs] after it reached the mediator.
 * [ringId] is the id its wake names, or null when the frame has none.
 */
class GroupRingFrame(val groupId: String, val callId: String, val from: String, val to: String, val ageMs: Long, val ringId: Long? = null) {
    override fun toString(): String = "GroupRingFrame(…)"
}

/** A member's ring key for the DID it sent from: a ring to that DID carries a token from it, and a higher [n] replaces it. */
class GroupRingKey(val groupId: String, val key: ByteArray, val n: Long)

/** One TURN or STUN server of a join grant. */
class GroupCallIceServer(val urls: List<String>, val username: String?, val credential: String?) {
    override fun toString(): String = "GroupCallIceServer(urls=${urls.size})"
}

/**
 * What `POST /gcall/join` returns: the SFU's signalling address, the room token and the relay servers.
 * Every member is a secret of the call, so [toString] names none.
 */
class GroupCallGrant(
    val sfuUrl: String,
    val token: String,
    val iceServers: List<GroupCallIceServer>,
    val ttlSeconds: Int,
) {
    override fun toString(): String = "GroupCallGrant(ice=${iceServers.size})"
}

/** Why a start or a join was not taken, or a call ended by itself. Each has a sentence of its own on screen. */
enum class GroupCallFailure {
    /** The starter has no `room` token to spend: the paywall of a 1:1 call. */
    NEEDS_SUBSCRIPTION,

    /** The mediator, the SFU or the network did not answer, or the mediator refused for a reason that is not the person's. */
    UNAVAILABLE,

    /** The room is unknown or has expired: the call is over. */
    GONE,

    /** The mediator takes no more starts or joins for now: too many of them in the last hour or day. */
    RATE_LIMITED,

    /** This device is in another call. */
    BUSY,

    /** This linked device has no DID of its own in the group yet, so it has no seat to sit under. */
    NOT_READY,

    /** The chosen path cannot be taken without the IP sheet being confirmed, or it was declined. */
    NOT_CONFIRMED,

    /** The selected local candidate was not a relay candidate, or the media stopped. */
    MEDIA,
}

/** What `gcall-open` came to. */
sealed interface GroupCallOpenResult {
    data object Opened : GroupCallOpenResult

    data class Failed(val failure: GroupCallFailure) : GroupCallOpenResult
}

/** What `POST /gcall/join` came to. */
sealed interface GroupCallJoinResult {
    class Granted(val grant: GroupCallGrant) : GroupCallJoinResult

    data class Failed(val failure: GroupCallFailure) : GroupCallJoinResult
}

/** The numbers every part of group calls agrees on. */
object GroupCallRules {
    /** A room lives 12 hours, and so does a call's secret on this device. */
    const val ROOM_LIFETIME_MS = 12L * 60 * 60 * 1000

    /** A group of at most this many members rings in the app. */
    const val RING_MAX_MEMBERS = 8

    /**
     * How far above our clock the `n` of a ring key is taken, the sender's clock when it made the key. A higher one is cut down to
     * this: as the higher `n` is kept, it would otherwise stand over every later key.
     */
    const val RING_KEY_MAX_AHEAD_MS = 24L * 60 * 60 * 1000

    /** When a main device first raises the `n` of its ring key where a linked device was ever listed, drawn for each group. */
    val RING_KEY_FIRST_RAISE_MS = 0L..5L * 24 * 60 * 60 * 1000

    /** How long after a raise the next one is, drawn anew. */
    val RING_KEY_RAISE_MS = 5L * 24 * 60 * 60 * 1000..9L * 24 * 60 * 60 * 1000

    /** The account raises at most one group's `n` in this long, so that no two groups get their numbers together. */
    const val RING_KEY_RAISE_GAP_MS = 24L * 60 * 60 * 1000

    /** How long after a linked device queued its ring key to a member it owes it again, drawn for each. */
    val RING_KEY_AGAIN_MS = 5L * 24 * 60 * 60 * 1000..9L * 24 * 60 * 60 * 1000

    /** A start older than this, by the time it was received, does not ring. */
    const val RING_MAX_AGE_MS = 45_000L

    /** A start that sat this long in the queue has its room looked at before it rings: the call may be over by now. */
    const val PEEK_MIN_AGE_MS = 2_000L

    /** A starter's ring to a member leaves up to this long after the start. */
    const val RING_SPREAD_MAX_MS = 3_000L

    /** How long a joiner stays alone in a room before it takes the call for over, after a tap on a call button. */
    const val EMPTY_ROOM_MS = 8_000L

    /** The same after Join on the strip or the ring, long enough for a member who is reconnecting to be back. */
    const val EMPTY_ROOM_JOIN_MS = 20_000L

    /** How long a joiner stays in a room where no member has proved to be there, from its own connection and from each return. */
    const val NO_PROOF_MS = 30_000L

    /** How long after a member's start was taken the end of the call leaves by itself; a later one goes behind another frame. */
    const val END_AT_ONCE_MS = 60_000L

    /** How long a linked device waits for a member it has asked for a key before it says that their app may be too old to hear it. */
    const val OUTDATED_AFTER_MS = 30_000L

    /** How long a linked device stays where nobody has proved themself while a member it has asked is in the room. */
    const val NO_PROOF_ASKED_MS = 5 * 60_000L

    /** The SFU's room limit. */
    const val MAX_PARTICIPANTS = 50

    const val SECRET_BYTES = 32
    const val PID_HEX_CHARS = 32
    const val ROOM_HEX_CHARS = 32

    /** Whether a chat takes a ring at [now]: not muted at all, a timed mute included, not hidden, and no group too large to ring ([members], 0 for a direct chat). */
    fun rings(mutedUntil: Long?, hidden: Boolean, members: Int, now: Long): Boolean = !hidden &&
        members <= RING_MAX_MEMBERS &&
        (mutedUntil == null || mutedUntil <= now)
}
