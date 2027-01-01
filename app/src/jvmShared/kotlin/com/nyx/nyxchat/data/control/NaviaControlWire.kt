package com.nyx.nyxchat.data.control

import com.nyx.nyxchat.data.navia.ForeignMediatorException
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.NoDeviceInit
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ControlWire] over [NaviaManager] and the socket: the pack never opens Navia again after a lock
 * ([NaviaManager.packRoutedIfOpen]), and the send waits for the mediator's ACK
 * ([WebSocketRepository.sendRouted]).
 *
 * A frame from a whistle account goes on that whistle's own link ([WhistleWire]) and never on the
 * main socket; a link that is not up is [WireResult.HELD], and the pass of the next link-up sends it.
 *
 * A NACK of a kind that repeating does not change ends the row ([WireResult.REFUSED]); one that
 * asks to wait, or a connection that is not there, ends the pass ([WireResult.HELD]) without a
 * sleep on the server's `retry_after`, which would hold every other row behind it. A recipient
 * nobody pays for is neither: its frames wait ([WireResult.UNPAID]) and the pass goes on.
 */
@Singleton
class NaviaControlWire @Inject constructor(
    private val naviaManager: NaviaManager,
    private val webSocketRepository: WebSocketRepository,
    private val whistleWire: WhistleWire,
    private val pay: PayFunding,
    private val devices: PeerDevices,
) : ControlWire {

    override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
        // The mediator wants a mark on the recipient: one token buys it, and the frame goes out once more
        return sendOnce(envelope, from, to, dial) ?: funded(envelope, from, to, dial)
    }

    private suspend fun funded(envelope: String, from: String, to: String, dial: Boolean): WireResult {
        val result = pay.fund(listOf(to), MarkKind.IN, from, group = false)
        // No token is no refusal: the row waits for one
        if (to in result.noToken) return WireResult.UNPAID
        if (to !in result.funded) return WireResult.HELD
        // Asked for payment again though a token was just spent: an attempt that counts, or every pass would spend one
        return sendOnce(envelope, from, to, dial) ?: WireResult.UNCONFIRMED
    }

    /** One try on the wire; null when the mediator asks for payment. */
    private suspend fun sendOnce(envelope: String, from: String, to: String, dial: Boolean): WireResult? {
        val whistle = try {
            whistleWire.carries(from)
        } catch (e: NaviaClosedException) {
            return WireResult.HELD
        }
        if (whistle) return sendFromWhistle(envelope, from, to, dial)
        val frame = try {
            // A frame that is no message of the user asks no linked device for a session
            withContext(NoDeviceInit()) { naviaManager.packRoutedIfOpen(message = envelope, from = from, to = to) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RatchetNoSessionException) {
            return WireResult.NO_SESSION
        } catch (e: NaviaClosedException) {
            return WireResult.HELD
        } catch (e: ForeignMediatorException) {
            // The recipient lives on another mediator: no later pack changes that
            return WireResult.REFUSED
        } catch (e: Exception) {
            Logger.w(TAG, "A control frame could not be packed: ${e.javaClass.simpleName}")
            return WireResult.UNCONFIRMED
        }

        // A linked device's frame from a mailbox of its own: the send of it would dial a link that is down
        if (!dial && frame.via?.let { !whistleWire.isUp(it) } == true) return WireResult.HELD
        return try {
            webSocketRepository.sendRouted(frame)
            WireResult.ACKED
        } catch (e: CancellationException) {
            throw e
        } catch (e: MediatorNackedException) {
            if (e.closed) devices.closed(to)
            if (e.code == NackCode.PAYMENT_REQUIRED) null else resultOf(e.code)
        } catch (e: FrameTooLargeException) {
            WireResult.REFUSED
        } catch (e: SendUnconfirmedException) {
            WireResult.UNCONFIRMED
        } catch (e: Exception) {
            // Not connected, or the socket refused the write: nothing was written
            Logger.w(TAG, "A control frame was not sent: ${e.javaClass.simpleName}")
            WireResult.HELD
        }
    }

    /** [send] from a whistle account: on its link, with the link's own answer. */
    private suspend fun sendFromWhistle(envelope: String, from: String, to: String, dial: Boolean): WireResult = try {
        when (val answer = whistleWire.send(from, to, envelope, openNavia = false, dial = dial)) {
            is AckResult.Acked -> WireResult.ACKED
            is AckResult.Nacked -> {
                if (answer.closed) devices.closed(to)
                resultOf(answer.code)
            }
            is AckResult.TimedOut -> WireResult.UNCONFIRMED
            is AckResult.NotConnected, is AckResult.Failed -> WireResult.HELD
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: RatchetNoSessionException) {
        WireResult.NO_SESSION
    } catch (e: NaviaClosedException) {
        WireResult.HELD
    } catch (e: ForeignMediatorException) {
        WireResult.REFUSED
    } catch (e: Exception) {
        Logger.w(TAG, "A control frame of a whistle was not sent: ${e.javaClass.simpleName}")
        WireResult.UNCONFIRMED
    }

    private fun resultOf(code: NackCode): WireResult = when (code) {
        NackCode.INVALID, NackCode.FORBIDDEN, NackCode.TOO_LARGE, NackCode.GONE, NackCode.NOT_CALLABLE -> WireResult.REFUSED
        // The id was processed before: an earlier send of this frame did get through
        NackCode.REPLAYED -> WireResult.ACKED
        NackCode.STALE_SESSION -> WireResult.UNCONFIRMED
        NackCode.PAYMENT_REQUIRED -> WireResult.UNPAID
        NackCode.RATE_LIMITED, NackCode.UPDATE_REQUIRED, NackCode.UNAVAILABLE -> WireResult.HELD
    }

    private companion object {
        const val TAG = "CONTROL_OUTBOX"
    }
}
