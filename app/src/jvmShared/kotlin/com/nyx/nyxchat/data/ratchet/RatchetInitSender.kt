package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * Sends the bare `init` frames (`navia-ratchet/1.0/init`) that ask a peer for a new session.
 *
 * The frame is the one peer frame that leaves without the ratchet: authcrypt from our DID proves
 * to the peer that the DID's key vouches for the identity key in the bundle. It is built by
 * [RatchetService.buildInit], which stores the bundle's account and the send time before the frame
 * exists, packed on an open Navia only (a locked app never reopens the store for it) and sent from
 * its own coroutine, so the inbound pipeline that asked for it never waits for the mediator.
 *
 * A frame that cannot go out now (Navia closed, no socket) is not retried here: a `failed` is asked
 * for again by the next undecryptable frame, ten minutes on at the earliest, and a `restored` by
 * the restore's own pass. The first frame of an accepted `init` ([sendHello]) is owed in the
 * database and sent by the sweep of the next connect when this one fails.
 */
@Singleton
class RatchetInitSender @Inject constructor(
    private val service: dagger.Lazy<RatchetService>,
    private val naviaManager: dagger.Lazy<NaviaManager>,
    private val webSocketRepository: dagger.Lazy<WebSocketRepository>,
    private val whistleWire: dagger.Lazy<WhistleWire>,
    @WebSocketScope private val scope: CoroutineScope,
) {

    /** Builds and sends one `init` from [ourDid] to [peerDid]; nothing when the rate limit forbids it. */
    suspend fun send(ourDid: String, peerDid: String, reason: InitReason, haveUntil: Long?) {
        val envelope = try {
            service.get().buildInit(ourDid, peerDid, reason, haveUntil)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The frame no session opened is acknowledged once it is asked for again
            if (e.isStoreFailure()) throw e
            Logger.e(TAG, "Could not build an init: ${e.javaClass.simpleName}")
            DiagLog.event(DiagCode.RATCHET_INIT_FAIL, DiagKey.ERR to 0)
            null
        } ?: return
        scope.launch {
            try {
                // A whistle account's frame goes on its own link, never on the main socket
                if (whistleWire.get().carries(ourDid)) {
                    whistleWire.get().sendUnconfirmed(ourDid, peerDid, envelope, openNavia = false)
                    return@launch
                }
                val frame = naviaManager.get().packRoutedIfOpen(envelope, ourDid, peerDid)
                webSocketRepository.get().sendRouted(frame)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "An init was not sent: ${e.javaClass.simpleName}")
                DiagLog.event(DiagCode.RATCHET_INIT_FAIL, DiagKey.ERR to 1)
                service.get().initNotSent(ourDid, peerDid)
            }
        }
    }

    /**
     * Sends [peerDid] the first frame of the session [ourDid] made from its `init`: an inner message
     * of type [RatchetWire.TYPE_HELLO] with no content, which leaves as a pre-key message and so gives
     * the sender of the `init` its session. The caller waits for the mediator's ACK, on an open
     * Navia only.
     *
     * @return whether the mediator took the frame; false leaves it owed
     */
    suspend fun sendHello(ourDid: String, peerDid: String): Boolean = try {
        val envelope = JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("type", RatchetWire.TYPE_HELLO)
            .put("body", "{}")
            .toString()
        if (whistleWire.get().carries(ourDid)) {
            whistleWire.get().send(ourDid, peerDid, envelope, openNavia = false) is AckResult.Acked
        } else {
            val frame = naviaManager.get().packRoutedIfOpen(envelope, ourDid, peerDid)
            webSocketRepository.get().sendRouted(frame)
            true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "A first frame was not sent: ${e.javaClass.simpleName}")
        false
    }

    /**
     * Whether a frame from [ourDid] can leave now: always for an account of the main socket, whose
     * sends say for themselves when they do not, and for a whistle account only while its link is
     * authenticated. False too when Navia is closed and the account cannot be told apart.
     */
    suspend fun canSendFrom(ourDid: String): Boolean = try {
        !whistleWire.get().carries(ourDid) || whistleWire.get().isUp(ourDid)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private companion object {
        const val TAG = "RatchetInitSender"
    }
}
