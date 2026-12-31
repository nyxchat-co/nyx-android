package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.utils.logging.Logger
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.net.URI
import java.net.URISyntaxException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What [NyxMessagingService] does with what FCM hands it, and [NyxUnifiedPushService] with what the
 * UnifiedPush connector hands it (`docs/protocols/push.md`, "The push"). The
 * wake is the same object on both: a decrypted UnifiedPush message carries it as its JSON body. A
 * wake posts a notification or nothing:
 * - a version 1 wake that opens under the current device push key, or else the pending one, and
 *   whose kinds the app reads, posts the notification of each kind, duplicates included, except
 *   that the chat kind posts nothing, and the neutral "New message" posts silently, while every chat
 *   that can wake the phone is muted for a time ([PushState.quietUntilMs]);
 * - one that opens but whose format or kinds the app does not read posts the neutral "New
 *   message";
 * - one that opens under neither key, or whose `p` is damaged, posts "New message" and sets
 *   pending-register, so the next authenticated connection registers a fresh key: the one state a
 *   wake writes;
 * - a message that is not a version 1 wake, any wake while push is off, any wake
 *   that came through a transport other than the selected one ([PushState.transport]) and, until
 *   that one is registered, the one it replaced ([PushState.previousTransport]), any wake
 *   while the last logout's token deletion is owed ([PushState.pendingLogoutCleanUp]), which makes
 *   it the logged-out account's, and any wake at an install that holds no token, no registration
 *   and no device push key, which makes it an erased install's, posts nothing and writes nothing.
 *   A UnifiedPush message the connector could not decrypt ([onUnifiedPushMessage]) is one of them.
 *
 * FCM dropping wakes ([onDeletedMessages]) posts "New message", since their kinds are unknown, under
 * the same exceptions. A new token ([onNewToken]) is recorded with a registration owed, while
 * push is on and Google is selected; a new endpoint ([onNewEndpoint]) the same, while
 * UnifiedPush is.
 *
 * It never dials, never reaches the socket, never writes Room and opens no Navia or SQLCipher key:
 * it is built from the push state, the device push keys, the notifier and the endpoint signal alone,
 * none of which the KeyGate guards, so a process FCM or the connector started derives nothing
 * (`PrePinInjectionGraphTest`, `KeyFreeProcessStartTest`). Neither a payload, a token nor an endpoint
 * reaches a log line. Every call blocks on
 * the Keystore and the push state file, as FCM's worker thread allows; none throws.
 */
@Singleton
class PushWakeHandler
@Inject
constructor(
    private val store: PushStateStore,
    private val keys: DevicePushKeys,
    private val notifier: WakeNotifier,
    private val endpointSignal: PushEndpointSignal,
    private val ring: com.nyx.nyxchat.data.call.RingWakeHandler,
) {
    private companion object {
        const val TAG = "PushWake"
        val UNREAD = setOf(NotificationKind.MESSAGE)

        /** The longest endpoint the mediator takes. */
        const val MAX_ENDPOINT_LENGTH = 2048

        /** `push.wake` outcomes. */
        const val WAKE_NOTIFIED = 0
        const val WAKE_NO_KEY = 1
        const val WAKE_RING = 2
        const val WAKE_FAILED = 3
        const val WAKE_CANCEL = 4

        /** 65 bytes (an uncompressed P-256 point) and 16 bytes, in base64url without padding. */
        const val P256DH_LENGTH = 87
        const val AUTH_LENGTH = 22
        val BASE64URL = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_'
    }

    /** A data message, its FCM data map as [data]. */
    fun onMessage(data: Map<String, String>, sentTimeMs: Long = 0L, highPriority: Boolean = true) = onWake(data, PushTransportKind.FCM, sentTimeMs, highPriority)

    /**
     * A message the UnifiedPush connector handed over: its [content] and whether the connector
     * decrypted it with this install's WebPush keys. One it could not decrypt posts nothing and
     * writes nothing.
     */
    fun onUnifiedPushMessage(content: ByteArray, decrypted: Boolean) {
        if (!decrypted) return
        val data = WakePayload.dataOf(content) ?: return
        onWake(data, PushTransportKind.UNIFIED_PUSH, 0L, true)
    }

    private fun onWake(data: Map<String, String>, via: PushTransportKind, sentTimeMs: Long, highPriority: Boolean) {
        try {
            val envelope = WakePayload.envelopeOf(data)
            if (envelope == WakePayload.Envelope.NotAWake) return
            val state = store.read()
            if (!state.posts(via)) return

            val plaintext = (envelope as? WakePayload.Envelope.Sealed)?.let { keys.open(state.currentKey, it) }
            if (plaintext == null) {
                Logger.i(TAG, "Wake opened under no device push key; registering again at the next connection")
                DiagLog.event(DiagCode.PUSH_WAKE, DiagKey.KIND to via.ordinal, DiagKey.OUTCOME to WAKE_NO_KEY)
                requestRegister()
                notifier.notifyWake(UNREAD)
                return
            }
            val kinds = WakePayload.kindsOf(plaintext)
            val rings = WakePayload.carriesRing(plaintext)
            val cancels = WakePayload.cancels(plaintext)
            val ringId = WakePayload.ringIdOf(plaintext)
            val dismiss = WakePayload.dismissTokenOf(plaintext)
            plaintext.fill(0)
            // A ring only starts the generic ring: it dials nothing and opens no key (`docs/protocols/calls.md`, "On the device")
            if (rings) ring.onRing(sentTimeMs, highPriority, ringId, dismiss)
            if (cancels) ring.onCancel(ringId)
            val outcome = when {
                rings -> WAKE_RING
                cancels -> WAKE_CANCEL
                else -> WAKE_NOTIFIED
            }
            DiagLog.event(DiagCode.PUSH_WAKE, DiagKey.KIND to via.ordinal, DiagKey.OUTCOME to outcome)
            if ((rings || cancels) && kinds == null) return
            post(kinds ?: UNREAD, state, silently = rings || ring.isRinging)
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Wake not handled: ${e.javaClass.simpleName}")
            DiagLog.event(DiagCode.PUSH_WAKE, DiagKey.KIND to via.ordinal, DiagKey.OUTCOME to WAKE_FAILED)
        }
    }

    /**
     * Posts [kinds], less the chat kind while every chat that can wake this phone is muted
     * ([PushState.quietUntilMs]): a wake names no chat, and a muted chat is silent whatever it
     * sends. The neutral "New message" stays, without a sound. The one chat the phone has ([PushState.soleChat]) is the one a tap opens.
     * Beside a ring everything shows [silently], and the notifier withholds "New message": a call's start wakes the phone too, and the ring has said it.
     */
    private fun post(kinds: Set<NotificationKind>, state: PushState, silently: Boolean = false) {
        val quiet = state.quietAt(System.currentTimeMillis())
        val shown = if (quiet) kinds - NotificationKind.CHAT else kinds
        // An unreadable wake may be a whistle's or a mailbox's, which no chat mute covers: it shows, silently
        val silent = when {
            silently -> shown
            quiet -> shown.intersect(UNREAD)
            else -> emptySet()
        }
        val loud = shown - silent
        if (silent.isNotEmpty()) notifier.notifyQuietWake(silent)
        val chat = state.soleChat
        when {
            loud.isEmpty() -> Unit
            chat != null && loud == setOf(NotificationKind.CHAT) -> notifier.notifyChatWake(chat)
            else -> notifier.notifyWake(loud)
        }
    }

    /** FCM dropped wakes it held for this device: too many, or a month offline. */
    fun onDeletedMessages() {
        try {
            val state = store.read()
            if (state.posts(PushTransportKind.FCM)) post(UNREAD, state)
        } catch (e: Exception) {
            Logger.w(TAG, "Dropped wakes not handled: ${e.javaClass.simpleName}")
        }
    }

    /** FCM handed this install a new [token]. */
    fun onNewToken(token: String) {
        try {
            store.update { state ->
                if (!state.on || state.transport != PushTransportKind.FCM || state.token == token) {
                    state
                } else {
                    state.copy(token = token, firebaseContacted = true).requestingRegister()
                }
            }
        } catch (e: Exception) {
            Logger.w(TAG, "New token not recorded: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The distributor handed this install the endpoint [url] with the receiver's WebPush keys
     * ([p256dh], [auth], base64url without padding). A changed endpoint or key is recorded with a
     * registration owed, while UnifiedPush is selected. Without keys, or with ones the mediator
     * would refuse, it counts as a failed registration ([onUnifiedPushRegistrationFailed]). Either
     * way [PushEndpointSignal] says an answer came, and says the state changed only when it did.
     */
    fun onNewEndpoint(url: String, p256dh: String?, auth: String?) {
        var recorded = false
        try {
            val keys = if (p256dh != null && auth != null && wellFormed(url, p256dh, auth)) WebPushKeys(p256dh, auth) else null
            if (keys == null) Logger.w(TAG, "Endpoint without usable WebPush keys; counted as a failed registration")
            store.update { state ->
                when {
                    !state.on || state.transport != PushTransportKind.UNIFIED_PUSH || keys == null -> state
                    state.token == url && state.webPush == keys && !state.distributorLost -> state
                    else -> {
                        recorded = true
                        state.copy(token = url, webPush = keys, distributorLost = false).requestingRegister()
                    }
                }
            }
        } catch (e: Exception) {
            recorded = false
            Logger.w(TAG, "New endpoint not recorded: ${e.javaClass.simpleName}")
        } finally {
            endpointSignal.signalAnswered(recorded)
        }
    }

    /**
     * The distributor could not register this install: nothing is recorded, and whoever waits for an
     * endpoint stops waiting. The registrar is not told, so it does not ask the distributor again
     * until a later connection; a push app that cannot register would answer each ask the same way.
     */
    fun onUnifiedPushRegistrationFailed() {
        Logger.w(TAG, "The UnifiedPush distributor did not register this install")
        endpointSignal.signalAnswered(recorded = false)
    }

    /**
     * The distributor reports this install unregistered: its app was removed, or the person removed
     * Nyx in it. While UnifiedPush is selected the endpoint is dropped and [PushState.distributorLost]
     * set; the registrar's next sync chooses the transport again, and declines a distributor that is
     * still installed. One that follows the app's own unregistering finds a state that no longer
     * selects UnifiedPush, and changes nothing.
     */
    fun onDistributorLost() {
        var recorded = false
        try {
            store.update { state ->
                if (!state.on || state.transport != PushTransportKind.UNIFIED_PUSH) {
                    state
                } else {
                    recorded = true
                    state.copy(token = null, webPush = null, vapid = null, distributorLost = true, pendingRegister = false)
                }
            }
        } catch (e: Exception) {
            recorded = false
            Logger.w(TAG, "Lost distributor not recorded: ${e.javaClass.simpleName}")
        } finally {
            endpointSignal.signalAnswered(recorded)
        }
    }

    private fun wellFormed(url: String, p256dh: String, auth: String): Boolean = url.length in 1..MAX_ENDPOINT_LENGTH &&
        isPublicHttps(url) &&
        p256dh.length == P256DH_LENGTH &&
        p256dh.all { it in BASE64URL } &&
        auth.length == AUTH_LENGTH &&
        auth.all { it in BASE64URL }

    /** The mediator takes only an `https` endpoint with a host, no user info and port 443, so anything else is a failed registration. */
    private fun isPublicHttps(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            return false
        }
        return uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null && (uri.port == -1 || uri.port == 443)
    }

    /**
     * Whether a wake that came through [via] may post under this state: on, through the transport
     * that is selected or, until the selected one is registered, the one it replaced
     * ([PushState.previousTransport]), whose registration the mediator keeps until then. Not the
     * logged-out account's, and not an erased or never registered install's: such an install holds
     * the defaults, which read as on, so it is told apart by holding no token, no registration and
     * no device push key.
     */
    private fun PushState.posts(via: PushTransportKind): Boolean = on &&
        !pendingLogoutCleanUp &&
        (transport == via || (registeredDay == null && previousTransport == via)) &&
        (token != null || registeredDay != null || currentKey != null)

    /** Sets pending-register; the post goes ahead when it cannot be written. */
    private fun requestRegister() {
        try {
            store.update { it.requestingRegister() }
        } catch (e: Exception) {
            Logger.w(TAG, "Pending register not recorded: ${e.javaClass.simpleName}")
        }
    }
}
