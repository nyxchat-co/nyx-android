package com.nyx.nyxchat.data.push

/**
 * A wake type a registration asks for (`docs/protocols/push.md`, "Registration").
 *
 * @property wire the name `push-register` sends
 */
enum class PushWakeType(val wire: String) {
    /** Message wakes: "New message", "New connection". */
    MESSAGE("message"),

    /** The ring of an incoming call (`docs/protocols/calls.md`, "Mediator control plane"): a HIGH-priority wake that starts the generic ring. */
    RING("ring"),
    ;

    companion object {
        /** The wake type named [wire], or null for a name this app does not know. */
        fun fromWire(wire: String): PushWakeType? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * The push transport the user selected (`docs/protocols/push.md`, "Registration"): what carries a wake to
 * this phone. One is selected at a time, and the mediator holds one registration per account for
 * the two Android transports.
 *
 * @property wire the `platform` `push-register` and `push-unregister` name it by
 */
enum class PushTransportKind(val wire: String) {
    /** Google's FCM; the default. */
    FCM("fcm"),

    /** A UnifiedPush distributor app, as WebPush. */
    UNIFIED_PUSH("unifiedpush"),
    ;

    companion object {
        /** The transport recorded as [wire], or null for a name this app does not know. */
        fun fromWire(wire: String?): PushTransportKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * The WebPush keys of this install's UnifiedPush endpoint, as the connector hands them out: the
 * receiver's P-256 public key and the 16-byte auth secret, each base64url without padding. The
 * mediator seals the wake with them; they open nothing on their own, but they stay out of every log.
 */
class WebPushKeys(
    val p256dh: String,
    val auth: String,
) {
    override fun equals(other: Any?): Boolean = other is WebPushKeys && p256dh == other.p256dh && auth == other.auth

    override fun hashCode(): Int = 31 * p256dh.hashCode() + auth.hashCode()

    override fun toString(): String = "WebPushKeys(<redacted>)"
}

/**
 * The push state of `docs/protocols/push.md`, kept by [PushStateStore].
 *
 * @property on a transport is selected, which the privacy level and what the phone has decide; on by default until the first sync
 * @property transport the transport that is selected while [on]: Google by default
 * @property token the FCM token this install last received, or null; while [transport] is
 *   [PushTransportKind.UNIFIED_PUSH] the UnifiedPush endpoint the distributor handed out, or null
 * @property webPush the WebPush keys of that endpoint, or null; set only for UnifiedPush
 * @property vapid the mediator's VAPID public key the UnifiedPush registration with the distributor
 *   was made with, or null; a session that carries another one owes a registration
 * @property distributorLost the distributor app was removed while UnifiedPush was selected: nothing
 *   is registered and no wake is expected until the next sync selects a transport again.
 * @property endpointRefused the mediator answered `invalid` to the UnifiedPush endpoint, which it
 *   can only be when the mediator cannot reach that push server (not https, not port 443, not a
 *   public host); the distributor is declined after three such answers
 * @property firebaseContacted something may have created a token or a Firebase Installation: set
 *   before every call that can, cleared once both are deleted, so turning push off
 *   and logging out contact Firebase only when there is something to delete there
 * @property pendingRegister a registration is owed to the mediator: a new token, a wake that opened
 *   under neither device push key, a turn on, or an attempt that was not ACKed
 * @property registerRequests how many times [pendingRegister] has been asked for, so an ACK clears
 *   it only when no new request came in while its frame was out
 * @property pendingUnregister `push-unregister "*"` is owed to the mediator, since push was
 *   turned off. Set together with [pendingRegister] only when push is turned back
 *   on before it was sent, which sends it first; any other later action clears the other.
 * @property registeredDay the epoch day of the last ACKed registration, or null when the mediator
 *   holds none
 * @property registeredWakes the wake types of that registration
 * @property currentKey the slot of the device push key that registration carried
 * @property previousTransport the transport this one replaced, while the replacement is not
 *   finished: set when a registered install moves to the other transport, cleared once the new
 *   registration is ACKed and what the old one holds (the FCM token and the Firebase Installation,
 *   or the distributor registration) is deleted. The mediator keeps the old row until that ACK, so
 *   until then a wake that comes through it still posts; null for an install that was not registered.
 * @property declinedDistributors the packages of installed distributors that the person turned down
 *   in the consent dialog, that told this install it was unregistered, or that never gave an endpoint
 *   the mediator accepts: none is used again while it stays installed, and the level's normal rule
 *   applies. Forgotten when a package is removed.
 * @property approvedDistributor the package of the distributor the person agreed to use, or null
 *   before any answer; with [approvedDistributorCert] it is the only distributor UnifiedPush uses
 * @property approvedDistributorCert the SHA-256 of that package's signing certificate when the person
 *   agreed; a package that now carries another one counts as unapproved
 * @property endpointFailures registrations through the selected distributor that gave no usable
 *   endpoint in a row; at three the distributor is declined
 * @property pendingLogoutCleanUp a logout could not delete the FCM token and the Firebase
 *   Installation, so the mediator may still wake this install for the account that logged out.
 *   The next sync deletes them before anything else, whatever the switch says, and registers
 *   nothing until they are gone; until then every wake is that account's, and posts nothing and
 *   writes nothing.
 * @property quietUntilMs while the clock is before it, every chat that can wake this phone is muted
 *   for a time, so a message wake posts nothing; 0 when one of them is not. The app writes it while
 *   it is open, since a wake cannot open the database to ask.
 * @property soleChat the local id of the one visible direct chat that can wake this phone, when there is
 *   exactly one; a tap on its wake opens it. Never a group's id, which its members share, and never a
 *   hidden chat's. Null otherwise.
 * @property dismissHeld the mediator may hold `dismiss: true` for this install's registration: set before such a frame goes out,
 *   cleared by the ACK of a registration without it or of an unregister. A raise of the privacy level withdraws it first.
 */
data class PushState(
    val on: Boolean = true,
    val transport: PushTransportKind = PushTransportKind.FCM,
    val token: String? = null,
    val webPush: WebPushKeys? = null,
    val vapid: String? = null,
    val distributorLost: Boolean = false,
    val endpointRefused: Boolean = false,
    val firebaseContacted: Boolean = false,
    val pendingRegister: Boolean = false,
    val registerRequests: Int = 0,
    val pendingUnregister: Boolean = false,
    val registeredDay: Long? = null,
    val registeredWakes: Set<PushWakeType> = emptySet(),
    val currentKey: DevicePushKeySlot? = null,
    val previousTransport: PushTransportKind? = null,
    val declinedDistributors: Set<String> = emptySet(),
    val approvedDistributor: String? = null,
    val approvedDistributorCert: String? = null,
    val endpointFailures: Int = 0,
    val pendingLogoutCleanUp: Boolean = false,
    val quietUntilMs: Long = 0L,
    val soleChat: String? = null,
    val dismissHeld: Boolean = false,
) {
    /** Whether a message wake at [nowMs] comes only from chats the person muted. */
    fun quietAt(nowMs: Long): Boolean = nowMs < quietUntilMs

    /** This state with a registration asked for: pending-register set, counted, and pending-unregister cleared. */
    fun requestingRegister(): PushState = copy(pendingRegister = true, pendingUnregister = false, registerRequests = registerRequests + 1)

    override fun toString(): String = "PushState(on=$on, transport=$transport, token=${if (token == null) "none" else "<redacted>"}, " +
        "webPush=$webPush, vapid=${if (vapid == null) "none" else "<redacted>"}, distributorLost=$distributorLost, endpointRefused=$endpointRefused, " +
        "firebaseContacted=$firebaseContacted, pendingRegister=$pendingRegister, registerRequests=$registerRequests, " +
        "pendingUnregister=$pendingUnregister, registeredDay=$registeredDay, registeredWakes=$registeredWakes, currentKey=$currentKey, " +
        "previousTransport=$previousTransport, declinedDistributors=${declinedDistributors.size}, approvedDistributor=${if (approvedDistributor == null) "none" else "set"}, endpointFailures=$endpointFailures, pendingLogoutCleanUp=$pendingLogoutCleanUp, quietUntilMs=$quietUntilMs, soleChat=${if (soleChat == null) "none" else "set"}, dismissHeld=$dismissHeld)"

    companion object {
        /**
         * What a logout leaves when it could not delete the FCM token and the Firebase
         * Installation: the defaults for whoever signs in next, with that deletion owed.
         */
        val LOGGED_OUT_CLEAN_UP_OWED = PushState(firebaseContacted = true, pendingLogoutCleanUp = true)

        /**
         * What a state that cannot be read stands for: off, with `push-unregister "*"` owed and the
         * Firebase clean-up to run. It fails closed: an install whose state was lost unregisters and
         * deletes its token, and the next sync chooses the transport again.
         */
        val UNREADABLE = PushState(on = false, pendingUnregister = true, firebaseContacted = true)
    }
}
