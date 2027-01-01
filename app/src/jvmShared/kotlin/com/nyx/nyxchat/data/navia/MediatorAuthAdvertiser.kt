package com.nyx.nyxchat.data.navia

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.repository.ReceiveDidAttributesReader
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.websocket.model.AdvertiseAttrs
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.WakeType
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * The one advertise writer (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"; `docs/protocols/push.md`, "Advertise attributes and hints"): advertises
 * one of our DIDs to the mediator and waits for the answer that names it, one advertise per DID at
 * a time.
 *
 * Advertising is an AUTH message packed from the DID being advertised straight to the mediator
 * DID; the mediator answers with `body.ids = [<our AUTH id>]` and only then will it route
 * deliveries for that DID to this socket.
 *
 * **Every advertise is live** (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): a control frame with
 * `body.session` set to the connection's nonce, sent through [MediatorControlClient] and answered
 * by an ACK or a NACK. The mediator binds the DID on that connection only when the nonce is the
 * connection's, so a frame captured from one socket binds nothing on another. On a connection
 * whose session lists `push/1` it also carries the DID's attributes, `class` and `wake`; on any
 * other it is the binding alone, and a change ([AdvertiseRequest.Changed]) sends nothing, as it
 * has no attribute to change. The call members `call` and
 * `call_auth` go out on a connection whose session lists `call/2`, and the wake type `ring` only
 * beside `call: true`. `call_auth` is the verifier of the ring token the peer presents
 * ([NaviaManager.callVerifierIfOpen]); the peer's DID never leaves the device. A DID whose verifier
 * cannot be derived goes out with `call: false`; while Navia is closed nothing goes out, and the next advertise retries.
 *
 * **One writer per DID.** Advertises of one DID are serialised, each one held from the moment its
 * attributes are read until its answer, so the attributes are read when the advertise is written
 * ([ReceiveDidAttributesReader]) and the last advertise of a DID always carries the newest state:
 * two changes of one conversation, or a change and a re-advertise pass that started before it,
 * cannot leave the older attributes last. Advertises of different DIDs run side by side.
 *
 * **Background delivery off** (`docs/protocols/push.md`, "Registration"): every `wake` goes out as `[]`, read
 * from the switch when the advertise is written, and the class stays.
 *
 * **NACKs.** A NACKed advertise had no effect, its `DIDS_MAP` binding included, and this writer
 * sends nothing again: the next pass, on the next connection, does. After `rate_limited`, and after
 * `unavailable` with `retry_after_s`, the writer also holds every further pass and change advertise
 * on that connection, so they wait for a later connection as the mediator asked. An advertise of a
 * DID coming into use ([AdvertiseRequest.Opening]) still goes out: its flow cannot work without the
 * binding, and reports the refusal to its user.
 *
 * **The wait is not optional.** A whistle DID that has not been ACKed has no reply path, so an
 * organisation that answers immediately would have its accept dropped before it reached the
 * mediator's routing table — and the source would sit on a `PENDING` conversation forever with
 * nothing to retry.
 *
 * **A linked device** is bound and rung under its own device DIDs, and a chat, a mute or a leave names the account's root, which
 * it holds no key for. Whatever DID a caller names, the DID it speaks as is the one advertised, so a change reaches the mediator
 * from every caller alike.
 *
 * The attribute reader and the device DIDs are held through a [dagger.Lazy]: they read Room, and building this writer
 * builds no database.
 */
@Singleton
class MediatorAuthAdvertiser @Inject constructor(
    private val controlClient: MediatorControlClient,
    private val navia: NaviaManager,
    private val attributes: dagger.Lazy<ReceiveDidAttributesReader>,
    private val backgroundDelivery: BackgroundDeliverySettingRepository,
    private val mailboxDids: MailboxDids,
    private val mailboxLinks: dagger.Lazy<MailboxLinks>,
    @WebSocketScope private val scope: CoroutineScope,
    private val deviceDids: dagger.Lazy<DeviceReceiveDids> = dagger.Lazy { DeviceReceiveDids.None },
) {

    /** One lock per DID, kept only while an advertise of that DID holds or waits for it. */
    private val locks = DidLocks()

    /** True while the account delete runs: no advertise is written, so none binds a DID after its `account-close` page. */
    @Volatile
    private var stopped = false

    fun setStopped(value: Boolean) {
        stopped = value
    }

    /** The connection on which the mediator asked to wait ([holdsAfter]), or null. */
    @Volatile
    private var heldConnection: Int? = null

    /**
     * Advertises [did] for [request], suspending until the mediator answers or [timeoutMs] elapses.
     * Waits first for any advertise of the same DID still in hand.
     *
     * [timeoutMs] defaults to [AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS] (30 s). An advertise is an
     * AUTH message (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"), so it reuses the connection AUTH's wait, with or
     * without attributes. The cold-Redis delay behind that budget applies to the first AUTH on a
     * socket only; advertises keep the same 30 s so one AUTH wait covers every flow and a busy
     * mediator gets the same slack on each. Callers use the default so every advertise shares it.
     *
     * @param request why [did] is advertised, which tells where its attributes come from
     * @return [Result.Success] when the mediator acknowledged this exact AUTH, and when there was
     *   nothing to send: a change on a connection without `push/1`, or a DID the pass listed that
     *   no longer receives. Every other outcome is a [Result.Error].
     */
    suspend fun advertise(
        did: String,
        request: AdvertiseRequest,
        timeoutMs: Long = AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS,
    ): Result<Unit> {
        val ours = speakingAs(did)
        // A mailbox is its own account on its own socket: the main socket never carries its binding, and only its ring verifier follows a change
        if (mailboxDids.isMailbox(ours)) {
            if (request == AdvertiseRequest.Changed) mailboxLinks.get().syncCallAuth(ours)
            return Result.Success(Unit)
        }
        return locks.withLock(ours) { advertiseLocked(ours, request, timeoutMs) }
    }

    /**
     * The DID this device advertises where [did] is named: on a linked device its own under the root [did], and otherwise [did]
     * itself, which a device DID or a link DID of ours already is.
     */
    private suspend fun speakingAs(did: String): String = try {
        deviceDids.get().speakingAs(listOf(did)).firstOrNull() ?: did
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A closed database, which the read of the attributes meets next and reports
        Logger.w(TAG, "Could not look up the DID this device speaks as (${e.javaClass.simpleName})")
        did
    }

    /**
     * Closes the old DID [did] of a chat that moved to a mailbox: a [AdvertiseRequest.Changed] advertise awaited until the mediator
     * acknowledged it. Unlike [advertise] it is an error when no frame could be sent, on a closed main socket or on a connection
     * that carries no attributes, so the caller keeps the DID's keys and tries again.
     */
    suspend fun advertiseClosing(did: String, timeoutMs: Long = AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS): Result<Unit> {
        val ours = speakingAs(did)
        return locks.withLock(ours) { advertiseLocked(ours, AdvertiseRequest.Changed, timeoutMs, mustSend = true) }
    }

    /**
     * Advertises [did] after a change to the conversation it belongs to ([AdvertiseRequest.Changed]),
     * on the writer's own scope, and returns at once. Best effort: a failure is logged without the
     * DID, and the next re-advertise pass, or the mediator's 30-day purge for a DID nothing
     * receives on any more, covers it.
     */
    fun advertiseLater(did: String) = advertiseIn(EmptyCoroutineContext, did)

    /** [advertiseLater] from work that a mailbox bounds: the launched advertise stays within [reach]. */
    fun advertiseLater(did: String, reach: MailboxReach) = advertiseIn(reach, did)

    /** [advertiseLater] for many DIDs, one after another: all at once they would hold up the messages sent on the same socket. */
    fun advertiseAllLater(dids: List<String>) {
        if (dids.isEmpty()) return
        scope.launch { dids.forEach { advertiseChanged(it) } }
    }

    private fun advertiseIn(context: CoroutineContext, did: String) {
        if (did.isBlank()) return
        scope.launch(context) { advertiseChanged(did) }
    }

    private suspend fun advertiseChanged(did: String) {
        if (advertise(did, AdvertiseRequest.Changed) is Result.Error) {
            Logger.d(TAG, "The advertise of a changed DID did not go through")
        }
    }

    /**
     * Whether an advertise written now carries attributes: the current connection's session lists
     * `push/1`. With no connection, or on any other, an advertise is the binding alone and a change
     * ([AdvertiseRequest.Changed]) sends nothing.
     */
    fun carriesAttributes(): Boolean = controlClient.lists(MediatorFeature.PUSH) || controlClient.lists(MediatorFeature.CALL)

    /** The body of [advertise]. The caller holds the lock of [did]. */
    private suspend fun advertiseLocked(did: String, request: AdvertiseRequest, timeoutMs: Long, mustSend: Boolean = false): Result<Unit> {
        if (stopped) return Result.Error(AppError.NetworkError("Advertising stopped: the account is being deleted"))
        val connection = controlClient.connection.value
        val withAttributes = connection != null && (connection.lists(MediatorFeature.PUSH) || connection.lists(MediatorFeature.CALL))
        // A change has nothing to advertise without attributes
        if (request == AdvertiseRequest.Changed && !withAttributes) {
            return if (mustSend) Result.Error(AppError.NetworkError("The connection carries no attributes to advertise")) else Result.Success(Unit)
        }
        if (connection == null) return Result.Error(AppError.NetworkError("WebSocket not connected"))
        if (request !is AdvertiseRequest.Opening && heldConnection == connection.id) {
            Logger.d(TAG, "Advertise held until a later connection, as the mediator asked")
            return Result.Error(AppError.NetworkError("The mediator asked to wait for a later connection"))
        }

        val members = if (withAttributes) {
            val attrs = try {
                attributes.get().attributesFor(did, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Type only: a Room error can quote the query and its arguments
                Logger.w(TAG, "Could not read the attributes of a DID to advertise (${e.javaClass.simpleName})")
                return Result.Error(AppError.DatabaseError("Could not read the advertise attributes"))
            } ?: return Result.Success(Unit)
            try {
                membersOf(did, attrs, backgroundDeliveryOn(), connection.lists(MediatorFeature.PUSH), connection.lists(MediatorFeature.CALL))
            } catch (e: NaviaClosedException) {
                // Not a DID that cannot be called: nothing is written, so no `call: false` reaches the mediator and the next advertise tries again
                Logger.d(TAG, "Advertise not sent: Navia is closed")
                return Result.Error(AppError.NetworkError("Navia is closed"))
            }
        } else {
            JSONObject()
        }

        val result = controlClient.request(
            type = DidCommTypes.AUTH,
            requires = emptySet(),
            members = members,
            from = did,
            timeoutMs = timeoutMs,
        )
        return outcomeOf(result, connection.id)
    }

    /**
     * The advertise members for [attrs]: `class` when there is one, and `wake`, empty while
     * background delivery is off.
     */
    private suspend fun membersOf(did: String, attrs: AdvertiseAttrs, backgroundDeliveryOn: Boolean, push: Boolean, call: Boolean): JSONObject {
        val callAuth = if (call && attrs.call == true) attrs.callAuth ?: callAuthOf(did, attrs.callPeer) else null
        return JSONObject().apply {
            if (push) {
                attrs.didClass?.let { put(FIELD_CLASS, it.wire) }
                val wake = if (backgroundDeliveryOn) attrs.wake else emptySet()
                val ringing = call && callAuth != null
                put(FIELD_WAKE, JSONArray(WakeType.entries.filter { it in wake && (it != WakeType.RING || ringing) }.map { it.wire }))
            }
            // A session that lists `call/2` takes the call attributes, over Tor too: the call's media leaves Tor, its signals do not
            if (attrs.call != null && call) put(FIELD_CALL, callAuth != null)
            if (callAuth != null) put(FIELD_CALL_AUTH, callAuth)
        }
    }

    /** The `call_auth` of [did]: the base64url verifier of the token its peer rings with, or null when there is no peer or no verifier.
     * Throws [NaviaClosedException] while Navia is closed: that is not an answer about the DID. */
    private suspend fun callAuthOf(did: String, peer: String?): String? {
        if (peer == null) return null
        return try {
            Base64Url.encode(navia.callVerifierIfOpen(did, peer))
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "No call verifier for a DID (${e.javaClass.simpleName}); advertising it as not callable")
            null
        }
    }

    /** The switch, read when the advertise is written. A switch that cannot be read counts as off, which wakes nothing. */
    private suspend fun backgroundDeliveryOn(): Boolean = try {
        backgroundDelivery.isOn()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Could not read the background delivery switch (${e.javaClass.simpleName}); advertising no wake")
        false
    }

    private fun outcomeOf(result: ControlResult, connectionId: Int): Result<Unit> = when (result) {
        ControlResult.Acked -> Result.Success(Unit)
        is ControlResult.Nacked -> {
            if (holdsAfter(result)) heldConnection = connectionId
            Logger.w(TAG, "The mediator refused an advertise (${result.code.wire})")
            Result.Error(AppError.NetworkError("Advertise refused: ${result.code.wire}"))
        }
        ControlResult.TimedOut -> Result.Error(AppError.NetworkError("Timeout waiting for server ACK"))
        ControlResult.ConnectionLost -> Result.Error(AppError.NetworkError("Connection lost while waiting for server ACK"))
        is ControlResult.NotSent -> Result.Error(AppError.NetworkError("Advertise not sent: ${result.reason}"))
        is ControlResult.Replied -> Result.Error(AppError.NetworkError("Unexpected reply to an advertise"))
    }

    /** `rate_limited`, and `unavailable` with `retry_after_s`: the mediator asked for a wait, which this connection will not outlast. */
    private fun holdsAfter(nack: ControlResult.Nacked): Boolean = nack.code == NackCode.RATE_LIMITED ||
        (nack.code == NackCode.UNAVAILABLE && nack.retryAfterSeconds != null)

    /**
     * A [Mutex] per DID, created when the first advertise of the DID asks for it and dropped when
     * the last one holding or waiting for it leaves, so the map holds only DIDs in hand. [Mutex]
     * is fair: advertises of one DID go in the order they asked.
     */
    private class DidLocks {
        private class Entry {
            val mutex = Mutex()
            var users = 0
        }

        private val entries = HashMap<String, Entry>()

        suspend fun <T> withLock(did: String, block: suspend () -> T): T {
            val entry = synchronized(entries) { entries.getOrPut(did) { Entry() }.also { it.users++ } }
            try {
                return entry.mutex.withLock { block() }
            } finally {
                synchronized(entries) {
                    entry.users--
                    if (entry.users == 0) entries.remove(did)
                }
            }
        }
    }

    private companion object {
        const val TAG = "MediatorAuth"
        const val FIELD_CLASS = "class"
        const val FIELD_WAKE = "wake"
        const val FIELD_CALL = "call"
        const val FIELD_CALL_AUTH = "call_auth"
    }
}

/** [MediatorAuthAdvertiser.advertiseLater] that keeps the caller's [MailboxReach], when one bounds it. */
internal suspend fun MediatorAuthAdvertiser.advertiseLaterWithin(did: String) {
    val reach = MailboxReach.current()
    if (reach == null) advertiseLater(did) else advertiseLater(did, reach)
}
