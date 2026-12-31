package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.push.model.DistributorConsentRequest
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.repository.DistributorConsentRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The push registrar of `docs/protocols/push.md`, "Registration": what this install tells the mediator with
 * `push-register` and `push-unregister`.
 *
 * **Two transports, one selected by the privacy level.** [selectTransport] derives off, Google (FCM)
 * or UnifiedPush ([PushState.on], [PushState.transport]) from the level and from what the phone has:
 * the Maximum level has no push; the standard level uses Google where it works, unless it was taken from the
 * offer of Standard, which keeps the transport of the level below for as long as the way back is stored; elsewhere UnifiedPush
 * is used only through a distributor the person approved ([PushState.approvedDistributor]) and whose
 * signing certificate is still the one approved. While an installed distributor has not been answered
 * for, nothing is selected and [request] asks the person once; "not now" declines it, and Google is
 * used where it works. With no way left, push is off. It runs at every sync and whenever a distributor is installed or
 * removed, so a lost distributor falls back to Google by itself. A [PushTransportClient] per transport
 * supplies the credential a registration carries. The mediator holds one registration per account for
 * the two: registering one deletes the other's row.
 *
 * **When it registers.** On each authenticated connection whose session lists `push/1`
 * ([syncOnConnection]), while push is on and the selected transport is available,
 * when pending-register is set, the computed `wakes` differ from the registered ones, the last
 * registration is 7 days old or more (a clock that went back counts as old), or, for UnifiedPush,
 * the session's VAPID key is not the one the endpoint was made for. Google is selected by default,
 * so the first such connection after the PIN registers where Play services answers; elsewhere
 * a distributor is used when one is installed. Nothing goes to a mediator that does
 * not list `push/1`, an old one and today's production included, and no token is fetched for it;
 * UnifiedPush also needs `unifiedpush/1` and its `vapid`, and without them nothing is asked of the
 * distributor either.
 *
 * **What it registers.** Google: `platform` `fcm` and the token ([PushTokens.tokenForRegistration],
 * which replaces the install's token first at the install's first registration,
 * `docs/protocols/push.md`, "What a woken app does"). UnifiedPush: `platform` `unifiedpush` and the distributor's
 * `endpoint` with its `p256dh` and `auth`, and no `token`. Both carry a fresh device push key in the
 * slot that is not current, and `wakes`: `message` while message notifications can show
 * ([WakeNotifier.canShowMessageWakes]), and `ring` while the session lists `call/2` and the ring
 * can show ([WakeNotifier.canShowRing]): without it the mediator never rings this phone, and a call
 * rings only while the app is open. When `wakes` would be empty it sends
 * `push-unregister` for the selected platform instead, if a registration exists.
 *
 * **Its answer.** An ACK makes the key current, deletes the previous one, and records the day and
 * the `wakes`; it clears pending-register unless a new request came in while the frame was out.
 * `forbidden` (the token or endpoint is registered under another account) and `invalid` replace it
 * ([PushTransportClient.replace]) and register the new one, once per connection. `rate_limited`,
 * and `unavailable` with `retry_after_s`, leave the registration owed to a later connection.
 * `unavailable` without `retry_after_s` means a later push frame of the account decides: the
 * frame is not sent again and its key does not become current; what a later connection sends is
 * built from the intent as it stands then. Every other answer, no answer within the control
 * client's 10 s, a lost connection and a frame that was never written leave it owed to a later
 * connection too, its key never current. The registration is recorded as owed before its frame
 * goes out, so a process that dies waiting registers at the next connection. An endpoint that did
 * not arrive from the distributor within [UnifiedPushTransport.ENDPOINT_WAIT_MS] leaves it owed too.
 *
 * **One push frame at a time.** A frame goes out only once the previous one is answered, and it is
 * built at send time from the intent: the choice, the credential and the computed `wakes`.
 * Pending-register and pending-unregister are both set only for the registration that follows
 * leaving the Maximum level while its `push-unregister "*"` is still owed, which is then
 * sent first; any other later action clears the other. A wake or a new token that asks for a
 * registration clears the owed unregister too.
 *
 * **Switching** ([selectTransport]) registers the new transport first and deletes the old one's token
 * afterwards: the mediator drops the old row on the ACK, and only once the selected transport is
 * registered does the sync delete what the other holds (the FCM token and the Firebase
 * Installation, or the UnifiedPush registration), never the device push keys, which belong to the
 * registration and not to a transport. Until then the old transport is [PushState.previousTransport]
 * and its wakes still post, since the mediator keeps waking through it; a switch that never
 * finishes (a push app that was never opened, a mediator without `unifiedpush/1`) leaves the old
 * transport working until that distributor is declined.
 * A `push-unregister "*"` owed from the Maximum level is still sent before the first registration of
 * the new choice. A distributor that is no longer installed is replaced by [selectTransport]; one that reports this install unregistered
 * while it stays installed, or never gives an endpoint, is declined
 * ([PushState.declinedDistributors]), and [PushEndpointSignal] runs a sync for an endpoint the distributor hands out later.
 *
 * **Off** ([selectTransport], at the Maximum level, or with no way to wake the phone): `push-unregister "*"` now, or at the next connection that lists `push/1`,
 * then the FCM token, the Firebase Installation, the UnifiedPush registration and both device push
 * keys are deleted, whatever the answer. Firebase is contacted only when it may hold a token or an
 * installation ([PushState.firebaseContacted]), so turning off creates neither. FCM auto-init is
 * never touched.
 *
 * **Logout** ([removeRegistration]): `push-unregister "*"` while the socket is up, then the same
 * deletions, the distributor's unregistration included, and the push state, whether or not it was
 * answered. When the FCM token cannot be deleted, the state that replaces the account's records the
 * deletion as owed ([PushState.pendingLogoutCleanUp]): the next sync, which comes after the next
 * PIN, makes it before anything else, whatever the choice says, and registers nothing until it went
 * through.
 *
 * Every frame goes out through [PushControl] (the mediator's control client), which packs on an
 * open Navia only. Neither a token, an endpoint nor a device push key reaches a log line.
 */
@Singleton
class PushRegistrar internal constructor(
    private val control: PushControl,
    private val store: PushStateStore,
    private val keys: DevicePushKeys,
    private val fcm: PushTransportClient,
    private val unifiedPush: PushTransportClient,
    private val gateway: UnifiedPushGateway,
    private val wakeNotifier: WakeNotifier,
    private val switchSignal: BackgroundDeliverySwitchSignal,
    private val endpointSignal: PushEndpointSignal,
    private val ioDispatcher: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val today: () -> Long,
    private val googlePush: () -> GooglePush,
    /** The privacy level in force; the Maximum level lets no push wake the phone, whatever the push state says. */
    private val level: () -> PrivacyLevel = { PrivacyLevel.STANDARD },
    /** Whether a raise of the level is under way: while it is, no registration says it takes a ring dismiss. */
    private val raisePending: () -> Boolean = { false },
    /** Whether the Standard in force came through the offer of Standard: the way back is still stored. */
    private val wayBackStored: () -> Boolean = { false },
) : PushRegistrationRepository,
    DistributorConsentRepository {
    @Inject
    constructor(
        control: PushControl,
        store: PushStateStore,
        keys: DevicePushKeys,
        fcm: FcmPushTransport,
        unifiedPush: UnifiedPushTransport,
        gateway: UnifiedPushGateway,
        wakeNotifier: WakeNotifier,
        switchSignal: BackgroundDeliverySwitchSignal,
        endpointSignal: PushEndpointSignal,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @WebSocketScope scope: CoroutineScope,
        routes: com.nyx.nyxchat.data.tor.MediatorRouteStore,
        availability: BackgroundDeliveryAvailability,
    ) : this(
        control = control,
        store = store,
        keys = keys,
        fcm = fcm,
        unifiedPush = unifiedPush,
        gateway = gateway,
        wakeNotifier = wakeNotifier,
        switchSignal = switchSignal,
        endpointSignal = endpointSignal,
        ioDispatcher = ioDispatcher,
        scope = scope,
        today = { TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()) },
        googlePush = availability::googlePush,
        level = { routes.level.value },
        raisePending = { routes.isRaisePending },
        wayBackStored = { routes.returnLevel() != null },
    )

    internal companion object {
        const val TAG = "PushRegistrar"

        const val TYPE_REGISTER = "https://didcomm.org/navia/1.0/push-register"
        const val TYPE_UNREGISTER = "https://didcomm.org/navia/1.0/push-unregister"

        const val PLATFORM_ALL = "*"

        /** A registration this many days old is refreshed; the mediator purges after 30. */
        const val REFRESH_DAYS = 7

        /**
         * At most this many push frames on one connection: an unregister the switch left owed, a
         * registration, and the registration of the token that replaced a refused one.
         */
        const val MAX_FRAMES_PER_SYNC = 4

        /** How long a raise of the privacy level waits for the withdrawal of the ring dismiss; what is left stays owed. */
        const val RAISE_WITHDRAW_WAIT_MS = 3_000L

        /** Registrations in a row through one distributor that may give no usable endpoint before it is declined. */
        const val MAX_ENDPOINT_FAILURES = 3

        /** How long a logout waits for the frame in flight and its own unregister. */
        const val LOGOUT_UNREGISTER_WAIT_MS = AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS * 2
    }

    /** One push frame at a time. */
    private val sendMutex = Mutex()

    private val consentRequest = MutableStateFlow<DistributorConsentRequest?>(null)

    override val request: StateFlow<DistributorConsentRequest?> = consentRequest.asStateFlow()

    init {
        // An endpoint the distributor hands out outside a registration (a new one, or its answer
        // after a sync gave up waiting) is registered at once, on the connection that is up. Only an
        // answer that changed the state counts: a failed registration would otherwise start a sync
        // that asks again, and be answered by the same failure
        scope.launch { endpointSignal.recorded.collect { syncOnConnection() } }
        // A push app installed or removed while the app runs moves the transport at once
        scope.launch {
            gateway.distributorsChanged.flowOn(ioDispatcher).collect {
                try {
                    selectTransport()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "Push transport not moved: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun transportOf(kind: PushTransportKind): PushTransportClient = when (kind) {
        PushTransportKind.FCM -> fcm
        PushTransportKind.UNIFIED_PUSH -> unifiedPush
    }

    private fun PushTransportKind.other(): PushTransportKind = if (this == PushTransportKind.FCM) PushTransportKind.UNIFIED_PUSH else PushTransportKind.FCM

    /** Bumped by each logout, so a sync that waited behind one sends nothing afterwards. */
    @Volatile
    private var epoch = 0

    /** Held for the whole of a logout's removal, so a sync of the next account begins after it and not in it. */
    private val removal = Mutex()

    /** What one push frame says. */
    private sealed interface Frame {
        data class Register(val wakes: Set<PushWakeType>) : Frame

        data class Unregister(val platform: String) : Frame
    }

    override suspend fun syncOnConnection() {
        withContext(ioDispatcher) {
            val started = removal.withLock { epoch }
            try {
                if (!finishLogoutCleanUp()) return@withContext
                reconcileTransport()
                sendMutex.withLock { sendOwedFrames(started) }
                cleanUpUnselected()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.w(TAG, "Push registration not brought up to date: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Leaving off for a transport also signals [BackgroundDeliverySwitchSignal], once the state is
     * written, so an authenticated connection's re-advertise pass runs once more.
     */
    override suspend fun selectTransport() {
        withContext(ioDispatcher) { reconcileTransport() }
        scope.launch { syncOnConnection() }
    }

    override suspend fun approve(packageName: String) {
        withContext(ioDispatcher) {
            val certificate = gateway.certificate(packageName) ?: return@withContext
            store.update {
                it.copy(approvedDistributor = packageName, approvedDistributorCert = certificate, declinedDistributors = it.declinedDistributors - packageName)
            }
        }
        selectTransport()
    }

    override suspend fun decline(packageName: String) {
        withContext(ioDispatcher) { store.update { it.copy(declinedDistributors = it.declinedDistributors + packageName) } }
        selectTransport()
    }

    /**
     * Google counts while it may come back (an update of Play services under way is not its absence),
     * so a moment of it never moves a registration. A distributor is used only once approved, and
     * [request] names the one still waiting for an answer.
     */
    private fun reconcileTransport() {
        val installed = gateway.distributors()
        val declined = settleDecline(installed)
        val state = store.read()
        val eligible = installed.filter { it !in declined }
        val approved = state.approvedDistributor?.takeIf { it in eligible && gateway.certificate(it) == state.approvedDistributorCert }
        val level = level()
        val googlePush = googlePush()
        val google = googlePush == GooglePush.AVAILABLE
        // A Standard taken from the offer keeps the transport of Medium: the way back is a tap, and Google hears nothing of this phone meanwhile
        val standardOnGoogle = level == PrivacyLevel.STANDARD && google && !wayBackStored()
        val asking = level.pushAllowed && !standardOnGoogle && approved == null && eligible.isNotEmpty()
        consentRequest.value = if (asking) eligible.min().let { DistributorConsentRequest(it, gateway.label(it), googlePush) } else null
        val target = when {
            !level.pushAllowed -> null
            standardOnGoogle -> PushTransportKind.FCM
            approved != null -> PushTransportKind.UNIFIED_PUSH
            asking -> null
            google -> PushTransportKind.FCM
            else -> null
        }
        val distributor = approved.takeIf { target == PushTransportKind.UNIFIED_PUSH }
        val selectionChanged = distributor != null && distributor != gateway.savedDistributor() && gateway.select(distributor)
        var wasOn = false
        store.update { state ->
            wasOn = state.on
            when {
                target != null -> select(state, target, selectionChanged)
                !state.on -> state
                else -> state.copy(
                    on = false,
                    pendingRegister = false,
                    pendingUnregister = state.registeredDay != null || state.pendingRegister || state.previousTransport != null,
                    previousTransport = null,
                )
            }
        }
        if (target != null && !wasOn) switchSignal.signalTurnedOn()
    }

    /**
     * The distributors that are declined after this look at the installed ones: one that was removed
     * is forgotten, and one that reported this install unregistered while it stayed installed is
     * declined, since the person removed Nyx in that app.
     */
    private fun settleDecline(installed: List<String>): Set<String> {
        val state = store.read()
        val unregistered = if (state.on && state.transport == PushTransportKind.UNIFIED_PUSH && state.distributorLost) gateway.savedDistributor() else null
        return store.update { current ->
            current.copy(declinedDistributors = current.declinedDistributors.filter { it in installed }.toSet() + listOfNotNull(unregistered?.takeIf { it in installed }))
        }.declinedDistributors
    }

    /**
     * [state] with [kind] selected and a registration owed. Moving to the other transport drops the
     * credential and the registration that belonged to the old one; the device push keys stay. The
     * mediator keeps the old row until the new one is ACKed, so a registered old transport is kept
     * as [PushState.previousTransport] until then. An owed `push-unregister "*"` from off stays owed.
     */
    private fun select(state: PushState, kind: PushTransportKind, selectionChanged: Boolean): PushState {
        val moved = state.transport != kind
        val unifiedPushRestart = kind == PushTransportKind.UNIFIED_PUSH && (!state.on || state.distributorLost)
        if (state.on && !moved && !selectionChanged && !state.distributorLost) return state
        val fresh = if (moved || selectionChanged || unifiedPushRestart) {
            state.copy(token = null, webPush = null, vapid = null, endpointFailures = 0)
        } else {
            state
        }
        val previous = when {
            !moved -> state.previousTransport
            !state.on -> null
            state.registeredDay != null -> state.transport
            else -> state.previousTransport?.takeIf { it != kind }
        }
        val unregisterOwed = !state.on && state.pendingUnregister
        return fresh.copy(
            on = true,
            transport = kind,
            distributorLost = false,
            endpointRefused = false,
            registeredDay = if (moved) null else state.registeredDay,
            registeredWakes = if (moved) emptySet() else state.registeredWakes,
            previousTransport = previous,
        ).requestingRegister().copy(pendingUnregister = unregisterOwed)
    }

    override suspend fun withdrawRingDismiss() {
        withContext(ioDispatcher) {
            try {
                if (!control.listsPush()) return@withContext
                withTimeoutOrNull(RAISE_WITHDRAW_WAIT_MS) { sendMutex.withLock { withdrawHeldDismiss() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Ring dismiss not withdrawn: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Registers again without the dismiss, with the token or endpoint on record, so that neither Google nor the push app is
     * asked for one. The registration is taken off only where nothing could be woken for, or where the mediator refuses the
     * frame or the credential itself; every other failure leaves the withdrawal owed.
     */
    private suspend fun withdrawHeldDismiss() {
        val state = store.read()
        if (!state.dismissHeld || !control.listsPush()) return
        val wakes = computedWakes()
        if (!state.on || wakes.isEmpty()) {
            unregister(PLATFORM_ALL)
            return
        }
        val answer = register(wakes, epoch, fromRecord = true)
        if (answer is ControlResult.Nacked && answer.code in TOKEN_REFUSALS) unregister(PLATFORM_ALL)
    }

    /** The credential [state] holds for its transport, or null. */
    private fun credentialOnRecord(state: PushState): PushCredential? {
        val token = state.token ?: return null
        return when (state.transport) {
            PushTransportKind.FCM -> PushCredential.Fcm(token)
            PushTransportKind.UNIFIED_PUSH -> state.webPush?.let { PushCredential.WebPush(token, it) }
        }
    }

    override suspend fun unregisterOnMediator() {
        withContext(ioDispatcher) {
            try {
                sendMutex.withLock {
                    if (control.listsPush() && store.read().registeredDay != null) unregister(PLATFORM_ALL)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Push registration not taken off the mediator: ${e.javaClass.simpleName}")
            }
        }
    }

    override suspend fun isUnregisterOwed(): Boolean = withContext(ioDispatcher) {
        val state = store.read()
        state.pendingUnregister || (!level().pushAllowed && (state.registeredDay != null || state.previousTransport != null))
    }

    override suspend fun removeRegistration() {
        withContext(ioDispatcher + NonCancellable) {
            removal.withLock {
                epoch++
                try {
                    // Before any network call: an app killed from here on does not leave a registration that counts for the next account
                    store.update { it.copy(registeredDay = null, registeredWakes = emptySet(), currentKey = null, pendingLogoutCleanUp = it.firebaseContacted) }
                } catch (e: Exception) {
                    Logger.w(TAG, "Push state not marked at logout: ${e.javaClass.simpleName}")
                }
                try {
                    withTimeoutOrNull(LOGOUT_UNREGISTER_WAIT_MS) {
                        sendMutex.withLock {
                            if (control.listsPush()) {
                                val result = control.send(TYPE_UNREGISTER, JSONObject().put("platform", PLATFORM_ALL), newId())
                                Logger.i(TAG, "Push unregister at logout: $result")
                            }
                        }
                    } ?: Logger.w(TAG, "Push unregister at logout not answered in time")
                } catch (e: Exception) {
                    Logger.w(TAG, "Push unregister at logout failed: ${e.javaClass.simpleName}")
                }
                val firebaseCleared = deleteTokenAndKeys()
                try {
                    // A token left alive keeps waking this install for the account that logged out,
                    // so its deletion stays owed (PushState.pendingLogoutCleanUp).
                    val left = (if (firebaseCleared) PushState() else PushState.LOGGED_OUT_CLEAN_UP_OWED).copy(on = level().pushAllowed)
                    if (left == PushState()) store.clear() else store.update { left }
                } catch (e: Exception) {
                    Logger.w(TAG, "Push state not cleared at logout: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Deletes the FCM token and the Firebase Installation that a logout could not
     * ([PushState.pendingLogoutCleanUp]), and the UnifiedPush registration and both device push keys
     * with them. True when nothing is
     * owed, or nothing is any more; false while the deletion still fails, and the caller then
     * registers nothing.
     */
    private suspend fun finishLogoutCleanUp(): Boolean {
        if (!store.read().pendingLogoutCleanUp) return true
        if (!deleteTokenAndKeys()) return false
        store.update { it.copy(pendingLogoutCleanUp = false) }
        Logger.i(TAG, "FCM token left by the last logout deleted")
        return true
    }

    /**
     * Sends what the intent owes the mediator, one frame after the other, until nothing is owed, a
     * frame is not ACKed, or a logout came after [started], the epoch the sync began in.
     */
    private suspend fun sendOwedFrames(started: Int) {
        var credentialReplaced = false
        repeat(MAX_FRAMES_PER_SYNC) {
            if (epoch != started) return
            val proceed = when (val frame = nextFrame(store.read()) ?: return) {
                is Frame.Register -> {
                    // An endpoint already found invalid on an earlier sync is not replaced again: each
                    // replacement is answered by the distributor, which runs the next sync.
                    val refusedBefore = store.read().endpointRefused
                    // Null: turned off, or to the other transport, while the credential was obtained; the intent is read again.
                    val result = register(frame.wakes, started) ?: return@repeat
                    if (result is ControlResult.Nacked && result.code in TOKEN_REFUSALS && !credentialReplaced && !refusedBefore) {
                        Logger.w(TAG, "Push registration refused (${result.code.wire}); registering a fresh credential")
                        transportOf(store.read().transport).replace(control.vapidKey())
                        credentialReplaced = true
                        true
                    } else {
                        result == ControlResult.Acked
                    }
                }
                is Frame.Unregister -> unregister(frame.platform)
            }
            if (!proceed) return
        }
    }

    /** The frame the intent owes the mediator on the current connection, or null for none. */
    private fun nextFrame(state: PushState): Frame? {
        if (!control.listsPush()) return null
        if (state.pendingUnregister) return Frame.Unregister(PLATFORM_ALL)
        if (!level().pushAllowed) {
            // The maximum level has no push: a registration still held there, because the state was not written before the level
            // moved, is taken off whatever the state says. An unanswered frame is sent again on the next connection
            return if (state.registeredDay != null || state.previousTransport != null) Frame.Unregister(PLATFORM_ALL) else null
        }
        if (!state.on) return null
        val kind = state.transport
        val vapid = control.vapidKey()
        if (kind == PushTransportKind.UNIFIED_PUSH) {
            if (!control.listsUnifiedPush() || vapid == null) return null
        }
        if (!transportOf(kind).isAvailable()) return null
        val wakes = computedWakes()
        if (wakes.isEmpty()) return if (state.registeredWakes.isNotEmpty()) Frame.Unregister(kind.wire) else null
        val registeredDay = state.registeredDay
        val stale = registeredDay == null || today() !in registeredDay until registeredDay + REFRESH_DAYS
        val vapidChanged = kind == PushTransportKind.UNIFIED_PUSH && state.vapid != vapid
        val dismissChanged = state.dismissHeld != asksDismiss(wakes)
        val due = state.pendingRegister || state.currentKey == null || state.registeredWakes != wakes || stale || vapidChanged || dismissChanged
        return if (due) Frame.Register(wakes) else null
    }

    /** `message` while a message wake can show, and `ring` while the session lists `call/2` and the ring can show. */
    private fun computedWakes(): Set<PushWakeType> = buildSet {
        if (wakeNotifier.canShowMessageWakes()) add(PushWakeType.MESSAGE)
        if (control.listsCall() && wakeNotifier.canShowRing()) add(PushWakeType.RING)
    }

    /** Whether a registration of [wakes] made now says this phone takes a ring dismiss: a ring at the Standard level, and no raise under way. */
    private fun asksDismiss(wakes: Set<PushWakeType>): Boolean = PushWakeType.RING in wakes && level() == PrivacyLevel.STANDARD && !raisePending()

    /**
     * Sends one `push-register` for [wakes] and applies its answer, which it returns; null when
     * push was turned off, or moved to the other transport, before the frame was
     * built, which then sends nothing. The registration is recorded as owed first; an ACK makes its
     * key current, unless the intent changed while the frame was out or a logout came after [started]. With [fromRecord] the
     * credential is the one on record and no transport is asked; null when there is none.
     */
    private suspend fun register(wakes: Set<PushWakeType>, started: Int, fromRecord: Boolean = false): ControlResult? {
        if (!level().pushAllowed) return null
        val kind = store.read().transport
        val fetched = try {
            if (fromRecord) null else transportOf(kind).credential(control.vapidKey())
        } catch (e: IOException) {
            if (kind == PushTransportKind.UNIFIED_PUSH && noteEndpointFailure()) return null
            throw e
        }
        val owed = store.update { state -> if (state.on && state.transport == kind) state.copy(pendingRegister = true) else state }
        if (!owed.on || owed.transport != kind || !level().pushAllowed) return null
        val credential = fetched ?: credentialOnRecord(owed) ?: return null
        val slot = owed.currentKey?.other ?: DevicePushKeySlot.A
        val key = keys.create(slot)
        val members = try {
            JSONObject()
                .put("platform", credential.platform)
                .also(credential::addTo)
                .put("push_key", Base64.getUrlEncoder().withoutPadding().encodeToString(key))
                .put("wakes", JSONArray(wakes.map { it.wire }))
        } finally {
            key.fill(0)
        }

        val dismiss = asksDismiss(wakes)
        // Absent says no. `false` is said only to withdraw, which the mediator counts apart from other registrations
        if (dismiss || owed.dismissHeld) members.put("dismiss", dismiss)
        // Before the write: a frame whose answer is lost may still have been taken
        if (dismiss) store.update { it.copy(dismissHeld = true) }

        val result = control.send(TYPE_REGISTER, members, newId(), unifiedPush = kind == PushTransportKind.UNIFIED_PUSH)
        DiagLog.event(DiagCode.PUSH_TOKEN, DiagKey.PROVIDER to kind.ordinal, DiagKey.OK to if (result == ControlResult.Acked) 1 else 0)
        if (result != ControlResult.Acked) {
            Logger.w(TAG, "Push registration not acknowledged: $result")
            if (kind == PushTransportKind.UNIFIED_PUSH && result is ControlResult.Nacked && result.code == NackCode.INVALID) {
                store.update { state -> if (state.transport == kind) state.copy(endpointRefused = true) else state }
            }
            return result
        }
        var current = false
        store.update { state ->
            if (!state.on || state.transport != kind || epoch != started) {
                state
            } else {
                current = true
                state.copy(
                    currentKey = slot,
                    registeredDay = today(),
                    registeredWakes = wakes,
                    dismissHeld = dismiss,
                    endpointRefused = false,
                    endpointFailures = 0,
                    pendingRegister = state.pendingRegister && state.registerRequests != owed.registerRequests,
                )
            }
        }
        if (current) keys.delete(slot.other)
        Logger.i(TAG, "Push registration acknowledged")
        return result
    }

    /**
     * Counts one registration through the selected distributor that gave no endpoint the mediator
     * takes. At [MAX_ENDPOINT_FAILURES] in a row the distributor is declined and the transport is
     * chosen again, so a push app that cannot work never keeps Google out. True when it was declined.
     */
    private fun noteEndpointFailure(): Boolean {
        val saved = gateway.savedDistributor()
        val counted = store.update { it.copy(endpointFailures = it.endpointFailures + 1) }
        if (counted.endpointFailures < MAX_ENDPOINT_FAILURES) return false
        store.update { it.copy(declinedDistributors = it.declinedDistributors + listOfNotNull(saved), endpointFailures = 0) }
        reconcileTransport()
        return true
    }

    /** Sends one `push-unregister` for [platform]; true when it was ACKed, which leaves the mediator holding no registration. */
    private suspend fun unregister(platform: String): Boolean {
        val result = control.send(TYPE_UNREGISTER, JSONObject().put("platform", platform), newId())
        if (result != ControlResult.Acked) {
            Logger.w(TAG, "Push unregister not acknowledged: $result")
            return false
        }
        store.update { state ->
            state.copy(
                pendingUnregister = if (platform == PLATFORM_ALL) false else state.pendingUnregister,
                registeredDay = null,
                registeredWakes = emptySet(),
                currentKey = null,
                previousTransport = if (platform == PLATFORM_ALL) null else state.previousTransport,
                // The row of a transport that is being left may still hold it
                dismissHeld = state.dismissHeld && platform != PLATFORM_ALL && state.previousTransport != null,
            )
        }
        keys.deleteAll()
        Logger.i(TAG, "Push unregister acknowledged")
        return true
    }

    /**
     * With push off, deletes what Firebase, the distributor and the Keystore still
     * hold of it. With a transport selected and registered, deletes what the other one holds: the
     * FCM token and the Firebase Installation, or the UnifiedPush registration. Never the device
     * push keys then, which belong to the registration the ACK just made current.
     */
    private suspend fun cleanUpUnselected() {
        val state = store.read()
        if (!state.on || !level().pushAllowed) {
            deleteTokenAndKeys()
            return
        }
        if (state.registeredDay == null || state.pendingLogoutCleanUp) return
        if (deleteTransport(transportOf(state.transport.other()))) {
            // Nothing of the old transport is left: the move is finished
            store.update { current ->
                if (current.transport == state.transport && current.registeredDay != null) current.copy(previousTransport = null) else current
            }
        }
    }

    /**
     * Deletes the FCM token and the Firebase Installation when there may be any, the UnifiedPush
     * registration, and both device push keys. True when Firebase holds nothing of this install any
     * more; false when its deletion failed. Never throws but a cancellation.
     */
    private suspend fun deleteTokenAndKeys(): Boolean {
        val firebaseCleared = deleteTransport(fcm)
        deleteTransport(unifiedPush)
        try {
            keys.deleteAll()
        } catch (e: Exception) {
            Logger.w(TAG, "Device push keys not deleted: ${e.javaClass.simpleName}")
        }
        return firebaseCleared
    }

    /** [PushTransportClient.deleteAll] for [transport]; true when it went through. Never throws but a cancellation. */
    private suspend fun deleteTransport(transport: PushTransportClient): Boolean = try {
        transport.deleteAll()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "${transport.kind.wire} registration not deleted; trying again later: ${e.javaClass.simpleName}")
        false
    }

    /** A fresh id for every attempt. */
    private fun newId(): String = UUID.randomUUID().toString()
}

/** The refusals that say the token or the endpoint itself is the problem. */
private val TOKEN_REFUSALS = setOf(NackCode.FORBIDDEN, NackCode.INVALID)
