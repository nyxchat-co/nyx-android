package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult.NotSent.Reason
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one client of the mediator's control plane (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle";
 * `docs/protocols/push.md`, "Registration" and step 6). The push registrar, the advertise writer and
 * its hints, attachments' `BlobControl` and calls' relay sender build on it; this class sends
 * nothing on its own.
 *
 * [request] sends one control frame and waits for its one answer: the mediator's ACK, or in its
 * place a content reply or a NACK. The frame goes out only on a connection whose session lists
 * every feature it needs, packed on an open Navia from the socket DID straight to the mediator DID
 * with `body.session` set to that connection's nonce, under a fresh UUID v4 id unless the caller
 * names one, and written on that connection only.
 *
 * The answers are decoded by `FrameDecoder`'s control stage, which hands them to the
 * [ControlCorrelator]. `docs/protocols/calls.md`, "On the device" gives the control channel to a coroutine of this client;
 * the stage lives in `FrameDecoder` instead, because the ACKs and NACKs of the connection AUTH, the
 * advertises, the liveness probe and the peer forwards arrive on it too and still resolve
 * `AckTracker` there.
 *
 * A request that times out asks the socket manager to probe that connection
 * ([WebSocketManager.probeAfterControlTimeout]), so a half-open socket is redialled; the answer to
 * the caller is [ControlResult.TimedOut] all the same.
 *
 * The client waits for no connection, retries nothing, and reads neither `retry_after_s` nor the
 * session's usability (`AppLockObserver.isSessionUsable`): each feature client owns those. It runs
 * the app lock's deadline check itself before it uses a key ([LockDeadlineCheck]), which stays
 * false while an engaged call holds a locked session open, so a call's relay still flows. Nothing
 * here opens Navia, and the nonce, the
 * request ids and the reply bodies stay out of every log line.
 *
 * It holds the socket manager through a [dagger.Lazy], so reading the connection never builds it.
 */
@Singleton
class MediatorControlClient @Inject constructor(
    private val correlator: ControlCorrelator,
    private val webSocketManager: dagger.Lazy<WebSocketManager>,
    private val naviaManager: NaviaManager,
    private val mediatorDidRepository: MediatorDidRepository,
    private val lockDeadlineCheck: LockDeadlineCheck,
) {
    private companion object {
        const val TAG = "MediatorControlClient"
        const val FIELD_SESSION = "session"
    }

    /**
     * The authenticated connection and its session, or null while there is none. A connection
     * without a session, or without a feature, is a fact about that connection only; callers that
     * judge across connections tell them apart by [MediatorConnection.id].
     */
    val connection: StateFlow<MediatorConnection?>
        get() = correlator.connection

    /** The id of the current connection, or null while there is none. */
    val connectionId: Int?
        get() = correlator.connection.value?.id

    /** True when the current connection's session lists [feature]. */
    fun lists(feature: MediatorFeature): Boolean = correlator.connection.value?.lists(feature) == true

    /** The mediator's VAPID public key in the current connection's session, or null when it lists no `unifiedpush/1`. */
    fun vapidKey(): String? = correlator.connection.value?.session?.vapid

    /**
     * Sends one control frame of [type] on the current connection and waits for its answer.
     *
     * In order: the app lock's deadline check; the connection, its session and the [requires]
     * features, with nothing packed or written when any is missing; the sender, [from] or else the
     * socket DID; the plaintext, `{id, type, from, to: [mediator DID], body}` with `body` a copy of
     * [members] and `session` set over it to the connection's nonce; the pack on an open Navia; a
     * check that the connection is still the one the frame was built for; the waiter, registered
     * before the write; the write on that connection; and the wait.
     *
     * It returns a [ControlResult] for every failure and throws only a [CancellationException],
     * after which no waiter is left behind. [ControlResult.NotSent] means nothing was written.
     *
     * @param requires the features the frame's type needs; empty for a frame that needs only the
     *   session, an advertise of a DID without attributes
     * @param members the body's members other than `session`; left as they are
     * @param id the frame's id: a fresh UUID v4 by default, for a request whose every attempt gets
     *   its own id; a `call-relay` sender passes the same id again
     * @param from the DID the frame is packed from: the socket DID by default; an advertise passes
     *   the DID it advertises
     * @param timeoutMs how long to wait for the answer; a later answer matches nothing
     */
    suspend fun request(
        type: String,
        requires: Set<MediatorFeature>,
        members: JSONObject = JSONObject(),
        id: String = UUID.randomUUID().toString(),
        from: String? = null,
        timeoutMs: Long = AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS,
    ): ControlResult {
        if (lockDeadlineCheck.lockIfDeadlinePassed()) return notSent(Reason.SESSION_CLOSING)
        val connection = correlator.connection.value ?: return notSent(Reason.NOT_CONNECTED)
        val session = connection.session ?: return notSent(Reason.NO_SESSION)
        if (!session.features.containsAll(requires)) return notSent(Reason.FEATURE_NOT_LISTED)

        // What a failure means, by how far the request has got
        var failure = Reason.NO_SOCKET_DID
        val result = try {
            val sender = from ?: mediatorDidRepository.getOwnMediatorDid() ?: return notSent(Reason.NO_SOCKET_DID)
            failure = Reason.PACK_FAILED
            val frame = pack(type, session, members, id, sender)
            if (correlator.connection.value?.id != connection.id) return notSent(Reason.CONNECTION_CHANGED)
            failure = Reason.SOCKET_REFUSED
            sendAndAwait(connection.id, id, frame, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            ControlResult.NotSent(Reason.NAVIA_CLOSED)
        } catch (e: Exception) {
            if (e is FrameTooLargeException) {
                // Reported by the write, in one line with the two sizes
                ControlResult.NotSent(Reason.FRAME_TOO_LARGE)
            } else {
                // Type only: a throwable skips the Logger sanitiser, and a pack error can quote its input
                Logger.w(TAG, "Control request failed before the write (${e.javaClass.simpleName})")
                ControlResult.NotSent(failure)
            }
        }
        Logger.d(TAG, "Control request ${type.substringAfterLast('/')}: $result")
        return result
    }

    /**
     * The first half of [request]: builds the plaintext of a control frame [id] of [type] from
     * [from] to the mediator DID, with `body` a copy of [members] and `session` set to the nonce of
     * [session], and packs it on an open Navia, or opens it first when [openNavia] is true. Throws
     * what the build or the pack throws, [NaviaClosedException] for a closed Navia.
     */
    private suspend fun pack(
        type: String,
        session: MediatorSession,
        members: JSONObject,
        id: String,
        from: String,
        openNavia: Boolean = false,
    ): String {
        val body = JSONObject(members.toString()).put(FIELD_SESSION, session.nonce)
        val plaintext: String = JSONObject()
            .put("id", id)
            .put("type", type)
            .put("from", from)
            .put("to", JSONArray().put(BuildConfig.FIXED_MEDIATOR_DID))
            .put("body", body)
            .toString()
        return if (openNavia) {
            naviaManager.packDirect(plaintext, from, BuildConfig.FIXED_MEDIATOR_DID)
        } else {
            naviaManager.packDirectIfOpen(plaintext, from, BuildConfig.FIXED_MEDIATOR_DID)
        }
    }

    /**
     * The second half of [request]: registers the waiter of [id] on the connection [connectionId],
     * writes [frame] on that connection and waits up to [timeoutMs] for the answer. The waiter is
     * dropped on the way out, so a late answer matches nothing.
     */
    private suspend fun sendAndAwait(connectionId: Int, id: String, frame: String, timeoutMs: Long): ControlResult {
        val waiter = correlator.register(connectionId, id) ?: return ControlResult.NotSent(Reason.ID_IN_USE)
        try {
            if (!webSocketManager.get().sendOnConnection(connectionId, frame)) {
                val gone = correlator.connection.value?.id != connectionId
                return ControlResult.NotSent(if (gone) Reason.CONNECTION_CHANGED else Reason.SOCKET_REFUSED)
            }
            val answer = withTimeoutOrNull(timeoutMs) { waiter.await() }
            if (answer != null) return answer
            // A written frame nobody answered may mean a socket that no longer carries frames: the
            // socket manager probes that connection (in the foreground), and redials a dead one
            webSocketManager.get().probeAfterControlTimeout(connectionId)
            return ControlResult.TimedOut
        } finally {
            correlator.unregister(id, waiter)
        }
    }

    private fun notSent(reason: Reason): ControlResult {
        val result = ControlResult.NotSent(reason)
        Logger.d(TAG, "Control request: $result")
        return result
    }
}
