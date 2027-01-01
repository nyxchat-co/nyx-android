package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.data.websocket.control.MediatorDirectFrame
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/**
 * The AUTH half of a connection (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): the
 * AUTH frame, the proof of work of an onion AUTH, and the wait for the
 * mediator's ACK of it.
 *
 * The mediator speaks first: a plaintext hello with a challenge that belongs to that socket alone.
 * [run] waits for it, packs the AUTH with the challenge echoed and the client record (`android` or `desktop`,
 * [buildNumber]) as one direct frame, and waits for the mediator's ACK of its id. A redial waits for
 * its own hello and packs its own AUTH, so no AUTH is ever sent twice, and a captured one names a
 * challenge no other socket has. An outdated build is never refused at AUTH: the ACK's session
 * carries `min_client`, and the mediator refuses only the forwards of a build below it
 * ([UpdateRequiredGate]).
 *
 * @param deviceEpoch read when each AUTH is packed: sent as `device_epoch` only when set, never
 * created here
 * @param buildNumber the build this app is, sent in the AUTH
 * @param routeStore the person's route and whether the onion route has accepted this account; null
 * in a test that runs the clearnet route only
 * @param powSolver the proof of work of an onion AUTH; null in a test that runs the clearnet route
 * only, and production always sets it
 */
internal class MediatorHandshake(
    private val naviaManager: NaviaManager,
    private val lockDeadlineCheck: LockDeadlineCheck,
    private val sender: MediatorSender,
    private val deviceEpoch: DeviceEpochRepository?,
    private val buildNumber: Long,
    private val routeStore: MediatorRouteStore?,
    private val powSolver: PowSolver?,
) {
    /**
     * The handshake up to the mediator's answer: [hello]'s challenge, the AUTH packed with it and
     * the wait for its ACK. A hello that does not come within the route's hello timeout, and an AUTH
     * that cannot be packed, end the connection like an AUTH that is not ACKed.
     *
     * @param onAuthSending called right before the AUTH is written
     * @param isCurrent whether [socket] is still the current connection's: the wait can span a
     *   redial or a disconnect
     * @return [AckResult.Acked] when the mediator ACKed the AUTH; any other result when the hello
     *   did not come, the connection was replaced or locked while it was awaited, the AUTH could not
     *   be packed, or the mediator did not answer it
     */
    suspend fun run(
        socket: WebSocket,
        authMessageId: String,
        authDid: String,
        hello: CompletableDeferred<String>,
        route: MediatorRoute,
        onAuthSending: () -> Unit = {},
        isCurrent: () -> Boolean,
    ): AckResult {
        val onion = route == MediatorRoute.ONION
        val helloMs = if (onion) AppConstants.Whistle.HELLO_TIMEOUT_MS else AppConstants.Mediator.HELLO_TIMEOUT_MS
        val helloFrame = withTimeoutOrNull(helloMs) { hello.await() }
        val challenge = helloFrame?.let(MediatorDirectFrame::helloChallengeOf)
        if (helloFrame == null || challenge == null) {
            Logger.e(TAG, "No hello from the mediator - the connection is dropped")
            return AckResult.TimedOut
        }
        // The lock deadline can pass in the wait: a connection that is no longer the current one,
        // or whose session is closing after a lock, packs no AUTH.
        if (!isCurrent() || lockDeadlineCheck.lockIfDeadlinePassed()) {
            return AckResult.NotConnected
        }
        // The onion listener's hello names the proof of work it asks for; the search runs before the pack
        val onionProof = if (onion) {
            solveOnionProof(helloFrame, challenge, authDid) ?: return AckResult.Failed("No proof of work for the onion AUTH")
        } else {
            null
        }
        // Navia's IO context, cancellable: a disconnect() during the pack ends the attempt
        val packedAuth = try {
            naviaManager.packDirect(
                message = createAuthMessage(authMessageId, authDid, challenge, onionProof),
                from = authDid,
                to = BuildConfig.FIXED_MEDIATOR_DID,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Type only: a throwable skips the Logger sanitiser, and a pack error can quote its input
            Logger.e(TAG, "AUTH could not be packed: ${e.javaClass.simpleName}")
            return AckResult.Failed("AUTH could not be packed")
        }
        Logger.i(TAG, "📦 Auth message prepared, length: ${packedAuth.length} chars - sending AUTH")
        onAuthSending()
        return sender.sendAndAwaitAck(
            socket = socket,
            messageId = authMessageId,
            packedMessage = packedAuth,
            timeoutMs = if (onion) AppConstants.Whistle.AUTH_ACK_TIMEOUT_MS else AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS,
            requireAuthenticated = false,
        )
    }

    /**
     * The AUTH message for the mediator: the [challenge] of the mediator's hello, echoed, and the
     * client record that names this build, so the mediator can hold it against its `min_client`.
     *
     * [onionProof] is the counter of the proof of work of an AUTH on the onion route: with it the
     * body also says `"account": "main"`, so the mediator treats the account as a chat account and
     * not as a whistle's. A clearnet AUTH carries neither.
     *
     * `to` is built as a JSON array because the mediator deserializes that field as
     * `Option<Vec<String>>` and a JSON string there fails the whole unpack. Note that today this
     * is defensive only: `NaviaManager.packDirect` reads just `id`, `type` and `body` out of this
     * string and takes the recipient from its own parameter, so the header written here never
     * reaches the wire.
     */
    private fun createAuthMessage(messageId: String, fromDid: String, challenge: String, onionProof: Long?): String {
        val message =
            JSONObject().apply {
                put("id", messageId)
                put("from", fromDid)
                put("to", JSONArray().put(BuildConfig.FIXED_MEDIATOR_DID))
                put("type", DidCommTypes.AUTH)
                put(
                    "body",
                    JSONObject().apply {
                        put("challenge", challenge)
                        put(
                            "client",
                            JSONObject().apply {
                                put("platform", BuildConfig.CLIENT_PLATFORM)
                                put("build", buildNumber)
                            },
                        )
                        // Only an install that restored an archive has an epoch. Never made up here:
                        // an old phone that minted one would supersede the phone that took over.
                        deviceEpoch?.get()?.let { put("device_epoch", it) }
                        // On the onion route the AUTH names the account's class and carries the proof of
                        // work that stands in for the clearnet's per-address limits. The counter is a u64
                        // on the wire; the search never gets near the sign bit.
                        if (onionProof != null) {
                            put("account", ACCOUNT_MAIN)
                            put("pow", JSONObject().put("n", onionProof))
                        }
                    },
                )
            }
        return message.toString()
    }

    /**
     * The counter that answers the onion hello's proof-of-work offer for [authDid], at the cheaper
     * bits once the mediator has accepted this account over the onion route and the dearer ones
     * before that ([MediatorRouteStore.onionEstablished]); null when the hello offers none this client
     * answers (another algorithm, more than [AppConstants.Whistle.POW_MAX_BITS] bits), the search
     * does not finish within [AppConstants.Whistle.POW_DEADLINE_MS] or it fails. The attempt then ends
     * as a failed AUTH and is redialled with the backoff.
     */
    private suspend fun solveOnionProof(helloFrame: String, challenge: String, authDid: String): Long? {
        val offer = MediatorDirectFrame.helloPowOf(helloFrame)
        if (offer == null || offer.alg != POW_ALG || maxOf(offer.bitsKnown, offer.bitsNew) > AppConstants.Whistle.POW_MAX_BITS) {
            Logger.w(TAG, "An onion hello asked for a proof of work this client does not give - not answered")
            return null
        }
        val solver = powSolver ?: return null
        val nonce = try {
            Base64.getUrlDecoder().decode(challenge)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val bits = if (routeStore?.onionEstablished == true) offer.bitsKnown else offer.bitsNew
        return try {
            withTimeoutOrNull(AppConstants.Whistle.POW_DEADLINE_MS) { solver.solve(nonce, authDid, bits) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable skips the Logger sanitiser
            Logger.w(TAG, "The proof of work failed (${e.javaClass.simpleName})")
            null
        }
    }

    private companion object {
        /** The `account` an onion AUTH of a chat account names; a whistle account's AUTH names none. */
        const val ACCOUNT_MAIN = "main"

        /** The algorithm of the onion hello's proof of work. */
        const val POW_ALG = "sha256"
    }
}
