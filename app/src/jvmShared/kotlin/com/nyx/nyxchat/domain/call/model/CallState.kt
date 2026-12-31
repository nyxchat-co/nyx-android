package com.nyx.nyxchat.domain.call.model

/** The states of the call state machine, named as in `docs/protocols/calls.md`, "State machine". */
enum class CallPhase {
    IDLE,

    /** Caller: the TURN grant and the offer are being prepared. */
    PREPARING,

    /** Caller: the offer is relayed and the 60 s ring timer runs. */
    OFFERED,

    /** Callee: a ring wake without an offer, or with one kept in memory after the session closed. Generic. */
    PENDING_UNLOCK,

    /** Callee: the app PIN is asked for in `CallActivity`. */
    UNLOCKING,

    /** Callee: after Answer and the PIN, the call lane drains to find the offer that rang. */
    FETCHING,

    /** Callee: a fresh offer rings; generic or named by the locked predicate. */
    RINGING,

    /** Callee: the user accepted; the answer is being prepared and relayed. */
    ACCEPTING,

    /** Both: the answer is applied or acknowledged, and ICE has 20 s to connect. */
    CONNECTING,
    ACTIVE,
    RECONNECTING,

    /** The last call is over; every event that starts a call is taken as in [IDLE]. */
    ENDED,

    ;

    /**
     * Engaged: the session close is deferred and the app may redial in the background
     * under the `phoneCall` FGS (decision A). Ringing and the push-woken states are not engaged.
     */
    val isEngaged: Boolean get() = this == PREPARING || this == OFFERED || this == ACCEPTING || this == CONNECTING || this == ACTIVE || this == RECONNECTING

    /** No call here: none yet, or the last one is over. */
    val isIdle: Boolean get() = this == IDLE || this == ENDED
}

/**
 * Who placed the call. The original callee is the polite peer of perfect negotiation; a
 * glare loser answers the winner's call, so it is that call's callee.
 */
enum class CallDirection { OUTGOING, INCOMING }

/**
 * What a call surface may show. [GENERIC] shows no name and no media; [NAMED]
 * shows the caller. System surfaces (Telecom, notifications) are generic always,
 * whatever this says.
 */
enum class CallPresentation { GENERIC, NAMED }

/**
 * The `calls.outcome` column. A call that reached `ACTIVE` is [ANSWERED], however it
 * ended; before that, the way it ended decides: the user's hang-up is [CANCELLED] for the caller
 * and [DECLINED] for the callee, a ring nobody took is [MISSED], and a failure is [FAILED].
 */
enum class CallOutcome { IN_PROGRESS, ANSWERED, MISSED, DECLINED, CANCELLED, FAILED, BUSY }

/**
 * Why a call failed, which picks the reason the user is shown. The transport maps a NACK code onto
 * it after its own single resend.
 */
enum class CallFailure {
    /** NACK `not_callable`: "{name} can't take calls right now". */
    NOT_CALLABLE,

    /** NACK `rate_limited`: "Too many call attempts, try again in a moment". */
    RATE_LIMITED,

    /** NACK `unavailable`, an unknown code, or a grant with no usable TURN URL: "Calls are unavailable right now". */
    UNAVAILABLE,

    /** NACK `invalid`, `stale_session`, `too_large` or `forbidden`, or a signal too large to send: a bug on one side. */
    REFUSED,

    /** NACK `payment_required` and no token to pay the callee's mark with: "You can call when they write to you first". */
    NEEDS_SUBSCRIPTION,

    /** No grant or no relay reply within the 10 s control-request wait. */
    NO_REPLY,

    /** Media could not be established, re-established or kept relay-only. */
    MEDIA,

    /** The group call an answered ring was for was not found: "The group call is not available right now". */
    GROUP_CALL_UNAVAILABLE,
}

/** How far the person has got with answering one ring. */
enum class AnswerIntent { NONE, AWAITING_PIN, AWAITING_ADDRESS, ANSWERING }

/**
 * What the UI, Telecom and the call service observe. Commands that must run exactly once travel
 * as `CallEffect`s instead; everything that follows from the phase (the Telecom call, the FGS,
 * the ringtone, which screen shows) is derived from this.
 */
data class CallState(
    val phase: CallPhase = CallPhase.IDLE,
    /** The current call, or null while a push-woken ring has no offer yet. */
    val call: CallView? = null,
    /** A call-waiting ring next to a non-terminal call. */
    val waiting: CallView? = null,
    /** How the last call ended; set in [CallPhase.ENDED] only. */
    val ended: CallEnded? = null,
    /** The call that ended, as [call] showed it, so the ended screen keeps the peer's name and avatar; set in [CallPhase.ENDED] only. */
    val endedCall: CallView? = null,
    /** A generic ring whose Answer was tapped: `CallActivity` shows the PIN pad. */
    val pinRequested: Boolean = false,
    /** Answer was tapped and the app is open, on a device that uses Tor: the screen shows the IP warning while the call is fetched. */
    val asksAddress: Boolean = false,
    /** How far the person has got with answering the [waiting] ring. */
    val waitingIntent: AnswerIntent = AnswerIntent.NONE,
    /** The call is over, but its `end`, its TURN releases or its log write are still going out. */
    val finishing: Boolean = false,
    /** The mailbox links the calls in play hold: the current call, a waiting ring, and a call whose `end` or release is still going out. */
    val linkHolds: LinkHolds = LinkHolds(),
    /** The peers of the calls in play, so a signal of a live call still finds its peer after the chat's DIDs moved. */
    val livePeers: LivePeers = LivePeers(),
    /** The group call that took the answered ring; set in [CallPhase.IDLE] only, until the next call. */
    val handOver: GroupHandOver? = null,
) {
    /** The call a screen shows: the current one, or the one that just ended. */
    val shownCall: CallView? get() = call ?: endedCall

    /**
     * The second caller the call screen offers beside the call: while that call is on, or rings on an unlocked phone. The PIN of a ring that
     * still needs one is that ring's, so the second caller waits behind it.
     */
    val secondCaller: CallView? get() = waiting.takeIf { isEngaged || call?.presentation == CallPresentation.NAMED }

    /**
     * Another call took the place of the one in [before], which ended. After glare it did not: the peer's call that won is, to the person,
     * the call they placed.
     */
    fun replaces(before: CallState): Boolean = call != null &&
        before.call != null &&
        call.callId != before.call.callId &&
        (phase == CallPhase.RINGING || livePeers.peers.first().conversationId != before.livePeers.peers.first().conversationId)

    /** The value of the app lock's engaged-call hook. */
    val isEngaged: Boolean get() = phase.isEngaged

    /** The session close waits: an engaged call, or the end of one that has not gone out yet. */
    val holdsSession: Boolean get() = isEngaged || finishing

    /** An incoming call, or a push-woken ring without its offer yet, that rings here and is not answered or over. */
    val ringsHere: Boolean get() = phase != CallPhase.IDLE && phase != CallPhase.ENDED && !phase.isEngaged && call?.direction != CallDirection.OUTGOING

    /** A ring that still plays its ringtone: Answer was not tapped yet, so no PIN pad, unlock, IP warning or fetch follows it. */
    val ringsAloud: Boolean get() = ringsHere && (phase == CallPhase.RINGING || phase == CallPhase.PENDING_UNLOCK) && !pinRequested && !asksAddress

    /** [ringsAloud], and the chat is not muted: the ringtone and the vibration play. A muted call still rings on screen and in its notification, with no sound. */
    val ringsWithSound: Boolean get() = ringsAloud && call?.muted != true

    /**
     * The person tapped Answer on a ring whose call is not read yet, so the way to the mediator is wanted. Never true for a ring that only
     * rings, nor after a lock took the answer back.
     */
    val wantsRoute: Boolean get() = (phase == CallPhase.UNLOCKING && pinRequested) || phase == CallPhase.FETCHING

    /** The PIN pad is for the second caller, answered on a locked phone: the PIN comes before the answer, as it does for a ring. */
    val asksPinForSecond: Boolean get() = waitingIntent == AnswerIntent.AWAITING_PIN && secondCaller?.presentation == CallPresentation.GENERIC

    /** `CallActivity` shows the PIN pad: after Answer on a generic ring, whether it came from the push ring or an offer. */
    val showsPinPad: Boolean get() = phase == CallPhase.UNLOCKING || (pinRequested && phase == CallPhase.RINGING)
}

/**
 * An answered ring that goes on as the group call [callId] in that call's own window. [hungUp]: the person hung up before that window
 * had the call, so it does not join.
 */
data class GroupHandOver(val callId: String, val hungUp: Boolean = false)

/** The peers of the current call and of a waiting one. [toString] leaves them out: a DID in a log links a relationship. */
data class LivePeers(val peers: List<CallPeer> = emptyList()) {
    override fun toString(): String = "LivePeers(…)"
}

/** Our mailbox DIDs whose links a call holds up. [toString] leaves them out: a DID in a log links a relationship. */
data class LinkHolds(val dids: Set<String> = emptySet()) {
    override fun toString(): String = "LinkHolds(…)"
}

/**
 * One call as a surface may show it. Under [CallPresentation.GENERIC] the conversation and every
 * media member are null, so a locked surface cannot show what it must not.
 */
data class CallView(
    val callId: CallId,
    val direction: CallDirection,
    val presentation: CallPresentation,
    val conversationId: String?,
    /** What the call was placed for: our own choice when outgoing, the offer's when incoming. */
    val requestedMedia: CallMedia?,
    /** What we send, once chosen. */
    val localMedia: CallMedia?,
    /** What the peer said it sends, once known. */
    val remoteMedia: CallMedia?,
    /** Our camera track is on; only meaningful while [localMedia] is video. */
    val cameraEnabled: Boolean?,
    /** A reserved `ringing` arrived for our offer. */
    val remoteRinging: Boolean,
    /** We share our screen. */
    val screenSharing: Boolean = false,
    /** Our screen was asked for and has not started or failed yet. */
    val screenStarting: Boolean = false,
    /** The peer shares its screen: its picture is drawn whole and can be zoomed. */
    val remoteScreenSharing: Boolean = false,
    /** The monotonic time the call first became active, or null before. */
    val connectedAtMs: Long? = null,
    /** The call's chat is muted: it rings with no sound. */
    val muted: Boolean = false,
    /**
     * The call's media leaves Tor (a mailbox chat, or the device uses Tor) and the person has not confirmed that yet: answering shows the IP
     * warning first. A second caller's is off where the call that is on covers it.
     */
    val warns: Boolean = false,
) {
    override fun toString(): String = "CallView(direction=$direction, presentation=$presentation, requestedMedia=$requestedMedia, localMedia=$localMedia, remoteMedia=$remoteMedia, cameraEnabled=$cameraEnabled, remoteRinging=$remoteRinging, screenSharing=$screenSharing, remoteScreenSharing=$remoteScreenSharing)"
}

/**
 * How a call ended. [reason] is the `end` reason that was sent or received, or null when none
 * applies (a push-woken ring that never had an offer, a local failure before the offer left).
 */
data class CallEnded(
    val outcome: CallOutcome,
    val reason: CallEndReason?,
    val failure: CallFailure?,
)

/**
 * One row of the visible call log, written only with keys open. The executor stamps the
 * wall-clock columns: `created_at` when the row is first written, `connected_at` the first time
 * [connected] is true, `ended_at` once [outcome] is terminal.
 */
data class CallLogEntry(
    val callId: CallId,
    val conversationId: String,
    val direction: CallDirection,
    val media: CallMedia,
    val outcome: CallOutcome,
    val connected: Boolean,
) {
    override fun toString(): String = "CallLogEntry(direction=$direction, media=$media, outcome=$outcome, connected=$connected)"
}
