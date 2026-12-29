package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallSignal

/**
 * The call constants of `docs/protocols/calls.md`, "State machine", the only normative source of them, plus the message
 * limits of the calls protocol and the limits of the calls protocol that the state machine applies. Every duration
 * is in milliseconds on the monotonic clock, except the relay `ttl_s` values, which travel in
 * seconds.
 */
object CallConstants {
    /** The caller's ring timer in `OFFERED`. */
    const val CALLER_RING_TIMEOUT_MS = 60_000L

    /** An offer rings only while `age_ms` is below this; the callee rings until `receipt + (this − age_ms)`. */
    const val ANSWERABLE_OFFER_AGE_MS = 50_000L

    /** An offer that sat this long in the queue is held for [QUEUED_OFFER_HOLD_MS] before it rings: its `end` may be right behind it. */
    const val QUEUED_OFFER_MIN_AGE_MS = 2_000L

    /** How long a queued offer waits for the `end` of its call before it rings; the ring deadline does not move. */
    const val QUEUED_OFFER_HOLD_MS = 1_500L

    /** The local ring deadline after a ring wake: `receipt + max(MIN, MAX − clamp(transit, 0, TRANSIT_CAP))`. */
    const val RING_WAKE_MAX_MS = 50_000L
    const val RING_WAKE_MIN_MS = 10_000L
    const val RING_WAKE_TRANSIT_CAP_MS = 40_000L

    /** The local ring deadline after a ring wake when no network time is available. */
    const val RING_WAKE_WITHOUT_NETWORK_TIME_MS = 40_000L

    /** The mediator sends a ring wake at once, or this long after the relay when a live presence entry has not ACKed it. */
    const val RING_WAKE_PRESENCE_CHECK_MS = 6_000L

    /** The FCM TTL of a ring wake: FCM drops one it could not deliver within this. */
    const val RING_WAKE_FCM_TTL_MS = 30_000L

    /** `FETCHING` gives up this long after it starts, and again this long after AUTH. */
    const val FETCH_WAIT_MS = 15_000L

    /** The first of the two waits when the dial goes over Tor, which has to start and find the onion service. */
    const val FETCH_WAIT_TOR_MS = 30_000L

    /** A ring wake in the foreground with a usable session and no offer redials after this. */
    const val FOREGROUND_REDIAL_MS = 5_000L

    /** `CONNECTING` gives up after this. */
    const val CONNECT_TIMEOUT_MS = 20_000L

    /** ICE `disconnected` for this long starts an ICE restart. */
    const val ICE_DISCONNECTED_RESTART_MS = 3_000L

    /** `RECONNECTING` gives up after this. */
    const val RECONNECT_GIVE_UP_MS = 30_000L

    /** `RECONNECTING` also gives up when this many restarts already ran within [RESTART_WINDOW_MS]. */
    const val MAX_RESTARTS_IN_WINDOW = 3
    const val RESTART_WINDOW_MS = 60_000L

    /** Half-trickle: a description goes out when gathering completes or this long after `setLocalDescription`. */
    const val HALF_TRICKLE_WAIT_MS = 1_500L

    /** An `ice` batch is flushed this long after its first candidate, unless it filled up first. */
    const val ICE_BATCH_WINDOW_MS = 250L

    /** The relay-only `getStats` guard looks again this long after a remote `prflx` matched no signalled relay address. */
    const val STATS_REMOTE_RECHECK_MS = 2_000L

    /** How often a connected call reads `getStats` for the quality indicator. */
    const val QUALITY_INTERVAL_MS = 3_000L

    /** TURN credentials are refreshed at this share of their lifetime: 480 s of the mediator's 600 s. */
    const val TURN_REFRESH_AT_PERCENT = 80

    /** The control-request reply wait ("other ACKs"): an `ice-servers` grant, a relay ACK. */
    const val CONTROL_REPLY_WAIT_MS = 10_000L

    /** `call_seen` keeps a call this long. */
    const val CALL_SEEN_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    /** The visible call log keeps a row this long. */
    const val CALL_LOG_RETENTION_MS = 90L * 24 * 60 * 60 * 1000

    /** The mediator-side lifetime of a queued `offer` or `end`, and so how long an outcome kept in memory can still match one. */
    const val OFFER_TTL_MS = 86_400_000L

    /** Each call keeps the last this many inbound `seq` values to drop redeliveries. */
    const val SEQ_WINDOW = 256

    /** More than this many rings from one peer within [RING_SPAM_WINDOW_MS] become silent missed calls. */
    const val RING_SPAM_LIMIT = 3
    const val RING_SPAM_WINDOW_MS = 120_000L

    /** After a process death, an unfinished call younger than this gets a best-effort `end{failed}`. */
    const val INTERRUPTED_END_WINDOW_MS = 120_000L

    /** Relay `ttl_s` of an `offer` or an `end`: a device that comes back within a day files the right outcome. */
    const val LONG_RELAY_TTL_S = 86_400

    /** Relay `ttl_s` of `answer`, `ice`, `renegotiate` and `ringing`. */
    const val SHORT_RELAY_TTL_S = 60

    /** `sdp` of an offer, answer or renegotiate, in characters. */
    const val MAX_SDP_CHARS = 32_768

    /** Candidates in one `ice` batch. */
    const val MAX_ICE_CANDIDATES = 16

    /** One candidate line, in characters. */
    const val MAX_CANDIDATE_CHARS = 512

    /** The serialised inner message stays under this many bytes, so the relay body stays under 64 KiB. */
    const val MAX_INNER_MESSAGE_BYTES = 49_152

    /** A `did:peer:2` DID in a relay's `next` or `sender`, in bytes. */
    const val MAX_DID_BYTES = 2_048

    /** How long a cancelled or finished ring id is remembered: past the 50 s a ring wake can still be redelivered. */
    const val SETTLED_RING_KEPT_MS = 60_000L

    /** How long an answer to a generic ring that ended with no call found still stands for a group call's, and that ring keeps a start from ringing. */
    const val UNEXPLAINED_RING_KEPT_MS = 60_000L

    /** How long one look of a group call at the ring it claimed keeps an answered one waiting. */
    const val CLAIM_HOLD_MS = 2_000L

    /** The relay `ttl_s` for [signal]: a constant per message type, never a clock. */
    fun relayTtlSeconds(signal: CallSignal): Int = when (signal) {
        is CallSignal.Offer, is CallSignal.End -> LONG_RELAY_TTL_S
        is CallSignal.Answer, is CallSignal.Ice, is CallSignal.Renegotiate, is CallSignal.ScreenShare, is CallSignal.Ringing -> SHORT_RELAY_TTL_S
    }

    /** Whether the relay of [signal] carries `wake: {"kind": "ring"}`: only an offer does. */
    fun relayRings(signal: CallSignal): Boolean = signal is CallSignal.Offer
}
