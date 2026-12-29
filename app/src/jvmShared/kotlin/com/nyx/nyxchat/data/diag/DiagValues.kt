package com.nyx.nyxchat.data.diag

import com.nyx.nyxchat.data.tor.TorBridgeSetting
import uniffi.navia_core.DidCommException
import uniffi.navia_core.RatchetException

/**
 * The integers the call sites give the table's `route` field. A value is part of the log: add at the
 * end, never renumber. 0 and 1 are `MediatorRoute`'s ordinals, the route of a dial.
 */
object DiagRoute {
    const val CLEARNET = 0
    const val ONION = 1
    const val MAILBOX = 2

    /** The main socket, where the sender does not know which of the two routes it runs on. */
    const val MAIN = 3
}

/**
 * The `reason` of `recv.drop`. 0 to 6 are the ordinals of the ratchet's `DropReason`; these follow.
 */
object DiagDrop {
    const val BARE_FRAME = 8
    const val BAD_ID = 9
    const val CLOCK = 10
}

/**
 * The `outcome` of `call.setup` for the wait of an answered push ring, so that the log shows where its time went. 0 to 6 are a one-to-one
 * call's media: up, or 1 and the ordinal of what failed.
 */
object DiagRingWait {
    /** The call that rang was read: an offer or the start of a group call. */
    const val READ = 7

    /** The mediator took the connection. */
    const val CONNECTED = 15
}

/**
 * The `outcome` of `call.setup` for one failed attempt to enter a group call's room. 15 is taken ([DiagRingWait]), and the table ends there.
 */
object DiagGroupJoin {
    /** The connection failed before any answer. */
    const val NO_ANSWER = 8

    /** Nothing came within the time one attempt has. */
    const val TIMED_OUT = 9
    const val TOR_NOT_RUNNING = 10
    const val HTTP_4XX = 11
    const val HTTP_5XX = 12

    /** A 2xx whose grant could not be used, or a redirect. */
    const val BAD_ANSWER = 13

    /** The room did not connect, or was lost. */
    const val MEDIA = 14
}

/** The `op` of `navia.err`: which call of the Navia layer failed. */
object DiagNaviaOp {
    const val INIT = 0
    const val PACK = 1

    /** The group call library set libwebrtc up by itself. It is no call of Navia's, but the table has no row for the library. */
    const val LIVEKIT_INIT = 2
}

/**
 * The `err` of an event that names a Navia failure: the variant of the error, never its message. 0 is
 * any other failure. The numbers are part of the log; add at the end.
 */
fun naviaErr(failure: Throwable): Int = when (failure) {
    is DidCommException.DatabaseException -> 1
    is DidCommException.DidGenerationException -> 2
    is DidCommException.Expired -> 3
    is DidCommException.GeneralException -> 4
    is DidCommException.NotRoutable -> 5
    is DidCommException.NotYetValid -> 6
    is DidCommException.PackingException -> 7
    is DidCommException.ParsingException -> 8
    is DidCommException.SenderNotProven -> 9
    is DidCommException.UnpackingException -> 10
    is DidCommException.ValidationException -> 11
    is RatchetException.BadMac -> 20
    is RatchetException.BadPickle -> 21
    is RatchetException.Duplicate -> 22
    is RatchetException.Gap -> 23
    is RatchetException.Internal -> 24
    is RatchetException.InvalidArgument -> 25
    is RatchetException.Malformed -> 26
    is RatchetException.MismatchedIdentityKey -> 27
    is RatchetException.MissingOneTimeKey -> 28
    is RatchetException.NonContributoryKey -> 29
    else -> 0
}

/** The `reason` of `tor.fail` for a stall or start code the controller reports; 0 is any other. */
fun torReason(code: String): Int = when (code) {
    "offline" -> 1
    "blocked" -> 2
    "no_onion_hosts" -> 3
    "invalid_bridge_line" -> 4
    "pt_start_failed" -> 5
    else -> 0
}

/** The `transport` of `tor.bootstrap`: how the client reached the network. */
fun torTransport(route: TorBridgeSetting): Int = when (route) {
    TorBridgeSetting.None -> 0
    TorBridgeSetting.Snowflake -> 1
    is TorBridgeSetting.Webtunnel, TorBridgeSetting.Unreadable -> 2
}
