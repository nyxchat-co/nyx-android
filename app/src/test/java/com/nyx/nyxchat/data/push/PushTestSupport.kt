package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject

/**
 * The UnifiedPush connector as the push tests drive it: the installed distributors, the saved one,
 * and every call it received. [register] answers like a distributor that answers at once, with
 * [onRegister] (which records the endpoint through a [PushWakeHandler], as the service does), and
 * with nothing when that is null, as one that does not answer.
 */
class FakeUnifiedPushGateway : UnifiedPushGateway {
    val calls = mutableListOf<String>()
    var installed: List<String> = emptyList()
    var saved: String? = null
    val certificates = mutableMapOf<String, String>()
    override val distributorsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    var onRegister: ((vapid: String) -> Unit)? = null

    /** Set when a call that must stay free of the connector is made. */
    var failure: Exception? = null

    override fun distributors(): List<String> = installed

    override fun label(packageName: String): String = "App $packageName"

    override fun certificate(packageName: String): String? = if (packageName in installed) certificates[packageName] ?: "cert-$packageName" else null

    override fun savedDistributor(): String? = saved

    override fun select(packageName: String): Boolean {
        calls += "select:$packageName"
        val changed = saved != packageName
        saved = packageName
        return changed
    }

    override fun register(vapid: String) {
        calls += "register"
        failure?.let { throw it }
        onRegister?.invoke(vapid)
    }

    override fun unregister() {
        calls += "unregister"
        saved = null
    }

    override fun unregisterQuietly() {
        calls += "unregisterQuietly"
        failure?.let { throw it }
        saved = null
    }
}

/** A [PushRegistrar] over the two real transports, [gateway] standing in for the connector. */
internal fun newPushRegistrar(
    control: PushControl,
    store: PushStateStore,
    keys: DevicePushKeys,
    tokens: PushTokens,
    availability: BackgroundDeliveryAvailability,
    wakeNotifier: WakeNotifier,
    switchSignal: BackgroundDeliverySwitchSignal,
    ioDispatcher: CoroutineDispatcher,
    scope: CoroutineScope,
    today: () -> Long,
    gateway: UnifiedPushGateway = FakeUnifiedPushGateway(),
    endpointSignal: PushEndpointSignal = PushEndpointSignal(),
    endpointWaitMillis: Long = 1_000L,
    level: () -> PrivacyLevel = { PrivacyLevel.STANDARD },
    wayBackStored: () -> Boolean = { false },
    raisePending: () -> Boolean = { false },
): PushRegistrar = PushRegistrar(
    control = control,
    store = store,
    keys = keys,
    fcm = FcmPushTransport(tokens, availability),
    unifiedPush = UnifiedPushTransport(gateway, store, endpointSignal, ioDispatcher, endpointWaitMillis),
    gateway = gateway,
    wakeNotifier = wakeNotifier,
    switchSignal = switchSignal,
    endpointSignal = endpointSignal,
    ioDispatcher = ioDispatcher,
    scope = scope,
    today = today,
    googlePush = availability::googlePush,
    level = level,
    wayBackStored = wayBackStored,
    raisePending = raisePending,
)

// fakes shared by the registrar tests

internal class Sent(val type: String, val members: JSONObject, val id: String, val unifiedPush: Boolean = false)

/** The control channel as the registrar sees it: answers in order, Acked when none is queued. */
internal class FakePushControl : PushControl {
    var listsPush = true
    var listsUnifiedPush = false
    var listsCall = false
    var vapid: String? = null
    val sent = mutableListOf<Sent>()
    val answers = ArrayDeque<ControlResult>()

    /** When set, every frame waits for it. */
    var pending: CompletableDeferred<ControlResult>? = null

    var onSend: (Sent) -> Unit = {}

    override fun listsPush(): Boolean = listsPush

    override fun listsUnifiedPush(): Boolean = listsUnifiedPush

    override fun listsCall(): Boolean = listsCall

    override fun vapidKey(): String? = vapid

    override suspend fun send(type: String, members: JSONObject, id: String, unifiedPush: Boolean): ControlResult {
        val frame = Sent(type, JSONObject(members.toString()), id, unifiedPush)
        sent += frame
        onSend(frame)
        pending?.let { return it.await() }
        return answers.removeFirstOrNull() ?: ControlResult.Acked
    }
}

/** FCM as the registrar sees it: the token stays the same until it is deleted. */
internal class RecordingTokenClient : PushTokenClient {
    val calls = mutableListOf<String>()

    /** The token FCM holds, or null. */
    var current: String? = null
    private var next = 0

    /** When set, every deleteToken throws it, as FCM does without Play services or a network. */
    var deleteFailure: Exception? = null

    /** Runs when a token is asked for, before it is handed out. */
    var onFetch: () -> Unit = {}

    /** When set, every deleteToken waits for it, as a deletion does without a network. */
    var deleteGate: CompletableDeferred<Unit>? = null

    override suspend fun deleteToken() {
        calls += "delete"
        deleteGate?.await()
        deleteFailure?.let { throw it }
        current = null
    }

    override suspend fun fetchToken(): String {
        calls += "fetch"
        onFetch()
        return current ?: "token-${++next}".also { current = it }
    }

    override suspend fun deleteInstallation() {
        calls += "deleteInstallation"
        current = null
    }
}

internal class FakeWakeNotifier : WakeNotifier {
    var canShow = true
    var canShowRing = true

    override fun notifyWake(kinds: Set<NotificationKind>) = Unit

    override fun canShowMessageWakes(): Boolean = canShow

    override fun canShowRing(): Boolean = canShowRing
}
