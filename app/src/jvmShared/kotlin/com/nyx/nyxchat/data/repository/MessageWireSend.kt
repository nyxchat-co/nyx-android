package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.repository.canSendFrom
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

// Writing packed copies to the mediator and reading its answer to each one, and the holds a send
// waits under.

/**
 * Marks a send that must not sleep on a `rate_limited` NACK ([sendConfirmed]): the outbox
 * replays, which run one message at a time under the sweep's lock, and the whistle flush, which
 * runs in the inbound dispatch stage.
 */
internal class NoRateLimitHold : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<NoRateLimitHold>
}

/**
 * Marks the sends of a message written before them: a resend of history ([resendUndelivered]) and
 * every replay of the outbox ([resend], [resendFailedRecipients]). The envelopes they build carry
 * the message's own time ([putSentAt]).
 */
internal class WrittenEarlier : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WrittenEarlier>
}

/** What [sendConfirmed] came to: the keys the mediator ACKed, whether it [held] the rest for an update, and whether a recipient's account is [gone]. */
internal class Wire<K>(val acked: List<K>, val held: Boolean, val gone: Boolean = false)

/** Who pays for a send: what a copy's key says of its recipient DID, the DID of ours its answer comes to, and whether it is a group fan-out. */
internal class Payment<K>(val recipient: (K) -> String, val ownDid: String?, val group: Boolean)

/**
 * Writes [copies] and reads the mediator's answer to
 * each one's forward id.
 *
 * A copy counts as sent when the mediator ACKed it; [onAcked] runs for it at once. A NACK of
 * `update_required` ends the send as [Wire.held]: the copies not yet ACKed are not tried again.
 * A NACK of `rate_limited` holds the send for its `retry_after_s` when that is at most
 * [AppConstants.Mediator.RATE_LIMIT_HOLD_MAX_SECONDS], and sends the copies it refused again,
 * packed anew under a new forward id, at most
 * [AppConstants.Mediator.RATE_LIMIT_MAX_HOLDS] times; the wait holds the conversation's send
 * queue, which keeps its messages in order. A longer `retry_after_s` (the mediator's answer to a
 * full queue or a spent daily quota is an hour) is not waited out: the copy stays unsent at once
 * for the caller to fail, and the outbox sends it again. So does every `rate_limited` copy of
 * a send under [NoRateLimitHold], the replays and the whistle flush, which hold a lock or the
 * inbound stage and so never sleep. Any other answer, or none, leaves the copy unsent for the
 * caller to fail.
 *
 * A NACK of `payment_required` funds the recipients it names, once per send ([PayFunding.fund]), and
 * sends the copies of the DIDs that got their mark again, packed anew; a copy whose DID could not be
 * funded stays unsent for the caller to fail, and the outbox sends it when the DID is parked for
 * ([com.nyx.nyxchat.domain.pay.PayParking]) wakes it.
 *
 * A NACK of `gone` (the recipient's account is closed) is final for that copy only: [onGone] runs for it, it is never
 * sent again, and the other copies go on.
 *
 * A write the socket refuses, or an exception, ends the send with what was ACKed so far.
 */
internal suspend fun <K> MessageRepositoryImpl.sendConfirmed(
    copies: List<Pair<K, RoutedFrame>>,
    failureLog: String,
    repack: suspend (K) -> RoutedFrame?,
    payment: Payment<K>,
    onGone: suspend (K) -> Unit = {},
    onAcked: suspend (K) -> Unit = {},
): Wire<K> {
    val acked = mutableListOf<K>()
    var pending = copies
    var holds = 0
    var funded = false
    var gone = false
    val holdAllowed = coroutineContext[NoRateLimitHold.Key] == null
    while (pending.isNotEmpty()) {
        val answers = answersTo(pending.map { it.second }, failureLog)

        val limited = mutableListOf<K>()
        val unpaid = mutableListOf<K>()
        var waitSeconds = 0L
        for ((index, copy) in pending.withIndex()) {
            when (val answer = answers[index]) {
                is AckResult.Acked -> {
                    acked += copy.first
                    onAcked(copy.first)
                }
                is AckResult.Nacked -> when (answer.code) {
                    NackCode.UPDATE_REQUIRED -> {
                        Logger.w(TAG, "The mediator refuses this build - the send stays queued until the app is updated")
                        return Wire(acked, held = true)
                    }
                    NackCode.RATE_LIMITED -> {
                        val seconds = (answer.retryAfterSeconds ?: AppConstants.Mediator.RATE_LIMIT_HOLD_DEFAULT_SECONDS)
                            .coerceAtLeast(1L)
                        if (holdAllowed && seconds <= AppConstants.Mediator.RATE_LIMIT_HOLD_MAX_SECONDS) {
                            limited += copy.first
                            waitSeconds = maxOf(waitSeconds, seconds)
                        } else {
                            Logger.w(TAG, "The mediator rate-limited a message copy for ${seconds}s - not held, the outbox sends it again")
                        }
                    }
                    NackCode.PAYMENT_REQUIRED -> if (funded) Logger.w(TAG, "The mediator still refuses a funded copy for payment") else unpaid += copy.first
                    NackCode.GONE -> {
                        Logger.w(TAG, "The mediator answered gone to a message copy - not sent again")
                        gone = true
                        if (answer.closed) devices.closed(payment.recipient(copy.first))
                        onGone(copy.first)
                    }
                    else -> Logger.w(TAG, "The mediator refused a message copy (${answer.code.wire})")
                }
                else -> Logger.w(TAG, "A message copy was not confirmed by the mediator")
            }
        }
        val again = mutableListOf<K>()
        if (unpaid.isNotEmpty()) {
            funded = true
            val result = pay.fund(unpaid.map(payment.recipient), MarkKind.IN, payment.ownDid, payment.group)
            again += unpaid.filter { payment.recipient(it) in result.funded }
        }
        if (limited.isNotEmpty() && ++holds <= AppConstants.Mediator.RATE_LIMIT_MAX_HOLDS) {
            Logger.d(TAG, "The mediator rate-limited ${limited.size} message copy(ies) - holding the send for ${waitSeconds}s")
            delay(waitSeconds * 1_000L)
            again += limited
        }
        if (again.isEmpty()) break
        pending = again.mapNotNull { key -> repack(key)?.let { key to it } }
    }
    return Wire(acked, held = false, gone = gone)
}

/**
 * The mediator's answer to each of [frames], each written alone, one after the other, as a plain send. A write the socket refuses, a frame over the budget or an
 * answer that does not come is [AckResult.NotConnected] for that frame, never a throw: one
 * copy's failure must not end the others, except an `update_required` NACK, which answers
 * every frame behind it unwritten. A failure is logged as [failureLog] and the
 * exception's type only.
 */
internal suspend fun MessageRepositoryImpl.answersTo(frames: List<RoutedFrame>, failureLog: String): List<AckResult> {
    val answers = mutableListOf<AckResult>()
    for (frame in frames) {
        // The mediator refuses every forward of this build, so the frames behind it are not written
        if (answers.lastOrNull().isUpdateRequired()) {
            answers += answers.last()
            continue
        }
        answers += try {
            webSocketRepository.sendRouted(frame)
            AckResult.Acked
        } catch (e: CancellationException) {
            throw e
        } catch (e: MediatorNackedException) {
            AckResult.Nacked(e.code, e.retryAfterSeconds, e.closed)
        } catch (e: Exception) {
            Logger.e(TAG, "$failureLog: ${e.javaClass.simpleName}")
            AckResult.NotConnected
        }
    }
    return answers
}

internal fun AckResult?.isUpdateRequired(): Boolean = this is AckResult.Nacked && code == NackCode.UPDATE_REQUIRED

/**
 * Whether [message] waits for an update of the app: the mediator refuses forwards of this build
 * (`update_required`, `WebSocketRepository.updateRequired`). It then stays `SENDING` and
 * unpacked, and [failStaleSendingMessages] leaves it alone until the build is accepted. One send
 * per [AppConstants.Mediator.UPDATE_REQUIRED_PROBE_INTERVAL_MS] is let through as a probe
 * ([WebSocketRepository.claimUpdateRequiredProbe]), so a mediator that takes the build again
 * is found out without a reconnect; the rows held meanwhile go out when the refusal lifts
 * (the outbox's release pass, which settles them to `FAILED` for the replay).
 */
internal fun MessageRepositoryImpl.heldForUpdate(message: Message): Boolean {
    if (webSocketRepository.updateRequired.value == null) return false
    if (webSocketRepository.claimUpdateRequiredProbe()) {
        Logger.d(TAG, "The mediator refused this build a while ago - sending as a probe")
        return false
    }
    Logger.w(TAG, "The mediator refuses this build - a message stays queued until the app is updated")
    return true
}

/**
 * Decides whether this send may put its first frame on the wire now. Waits up to
 * [AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS] for an authenticated socket first.
 *
 * A dropped socket usually re-authenticates about half a second later, and a message sent in
 * that window would go FAILED on the spot although the connection was back a moment later.
 * The row stays `SENDING` and registered in [inFlight] for the whole wait, so the stale sweep
 * leaves it alone, and the outbox, which replays only `FAILED` rows, cannot send it a second
 * time. Outbox replays pass through here as well; the sweep runs only while the socket is
 * authenticated and is cancelled when it drops, so for a replay the wait returns at once.
 *
 * A send that met a down socket, on arrival ([arrivedOffline]) or when its turn in the queue
 * came, goes to the outbox without waiting when its conversation already holds an older
 * `FAILED` message. The outbox replays oldest first, about two seconds after the socket
 * authenticates, so a send that went out on the reconnect itself would overtake that backlog
 * at the recipient: a message written after one that failed would arrive before it. Going
 * `FAILED` puts it at the back of the backlog, in the order the user wrote it, which is how
 * every send made during an outage behaved before the wait existed. A send made while the
 * socket is up skips this check, so an old message the outbox has given up on never holds a
 * live conversation back.
 *
 * The check runs once, with the conversation's send queue held. Every other send in the
 * conversation that could leave a row `FAILED` is either finished and settled, or queued
 * behind this one.
 *
 * A first send that finds the socket down is not settled `FAILED`: it stays `SENDING` for the
 * connection ([holdOrFail]), so a message written offline reads as sending, not as failed.
 * Once an older message of the conversation is held that way, the next one is held at once
 * without waiting again, also when the socket has come back and the sweep that replays the
 * held message has not run yet: sending first would put it ahead of the older one.
 *
 * A mailbox DID [fromDid] sends on its own link, which dials when the frame goes, so it never waits for the main socket.
 *
 * @return [WireReadiness.BEHIND_FAILED] when the message belongs in the outbox behind an older
 * failed message, [WireReadiness.NOT_CONNECTED] when an older message is held, or the socket is
 * still not authenticated once the wait is over
 */
internal suspend fun MessageRepositoryImpl.readyForWire(message: Message, arrivedOffline: Boolean, fromDid: String): WireReadiness {
    val onMailbox = !webSocketRepository.isConnected.value && webSocketRepository.hasMailboxRoute(fromDid)
    val mustWait = (arrivedOffline && !onMailbox) || !webSocketRepository.canSendFrom(fromDid)
    if (mustWait && holdsOlderFailedMessage(message)) {
        Logger.i(TAG, "Socket down behind an older failed message - leaving this send to the outbox")
        return WireReadiness.BEHIND_FAILED
    }
    if (holdsOlderHeldMessage(message)) {
        // The message before it waits for the connection's sweep, which replays it a moment
        // after the socket authenticates: waiting again would only queue the conversation's
        // sends behind each other, and sending first would reorder them
        Logger.i(TAG, "Behind an older held message - holding this send too")
        return WireReadiness.NOT_CONNECTED
    }

    val connected = onMailbox || webSocketRepository.awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)
    if (!connected) {
        Logger.e(TAG, "WebSocket not connected")
    }
    return if (connected) WireReadiness.READY else WireReadiness.NOT_CONNECTED
}

/** Where a send stands once the wait for the socket is over ([readyForWire]). */
internal enum class WireReadiness {
    /** The socket is authenticated: send. */
    READY,

    /** An older message of the conversation is `FAILED`: this one joins it, in order. */
    BEHIND_FAILED,

    /** The socket is still not authenticated. */
    NOT_CONNECTED,
}

/** Whether [message]'s conversation holds a `FAILED` message written before it. */
internal suspend fun MessageRepositoryImpl.holdsOlderFailedMessage(message: Message): Boolean = messageDao.getFailedMessages().any {
    it.conversationId == message.conversationId && it.timestamp < message.timestamp
}

internal data class HeldSend(val conversationId: String, val timestamp: Long)
