package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallJoinResult
import com.nyx.nyxchat.domain.gcall.GroupCallOpenResult
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** The mediator's group-call control type (`docs/protocols/group-calls.md`, "Mediator"). */
internal object GroupCallControlTypes {
    const val GCALL_OPEN = "https://didcomm.org/navia/1.0/gcall-open"
}

/**
 * The mediator side of a group call: `gcall-open` on the socket that owns our group DID (the main socket, or
 * the mailbox's own link for a mailbox DID), with the pay retry of a 1:1 ring; and the anonymous join request
 * ([GroupCallJoinClient]).
 *
 * `payment_required` funds our own DID with a `room` mark and sends once more under a fresh id; with no token
 * to spend the call is [GroupCallFailure.NEEDS_SUBSCRIPTION]. A `replayed` NACK means the first attempt went
 * through. The same room and verifier opened twice is ACKed twice, so an open whose answer did not come is sent again under its id.
 *
 * An open on the main socket waits [SOCKET_WAIT_MS] for a session that lists group calls, so a call placed right after the app
 * opened, or while the socket reconnects, goes out once it is there.
 */
@Singleton
class GroupCallGate @Inject constructor(
    private val control: MediatorControlClient,
    private val mailboxes: dagger.Lazy<MailboxLinks>,
    private val pay: PayFunding,
    private val joiner: GroupCallJoinClient,
) : GroupCallGatePort {

    override suspend fun open(ourDid: String, room: String, roomAuth: String): GroupCallOpenResult {
        val mailbox = mailboxes.get().takeIf { it.owns(ourDid) }
        var paid = false
        var id = UUID.randomUUID().toString()
        repeat(MAX_ATTEMPTS) {
            val members = JSONObject().put("did", ourDid).put("room", room).put("room_auth", roomAuth)
            val result = if (mailbox != null) {
                mailbox.dial(ourDid)
                mailbox.request(ourDid, GroupCallControlTypes.GCALL_OPEN, FEATURES, members, AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS).result
            } else {
                withTimeoutOrNull(SOCKET_WAIT_MS) { control.connection.first { it?.lists(MediatorFeature.GCALL) == true } } ?: return GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE)
                control.request(GroupCallControlTypes.GCALL_OPEN, FEATURES, members, id = id)
            }
            when (result) {
                ControlResult.Acked -> return GroupCallOpenResult.Opened
                is ControlResult.Nacked -> when (result.code) {
                    NackCode.REPLAYED -> return GroupCallOpenResult.Opened
                    NackCode.PAYMENT_REQUIRED -> {
                        if (paid) return GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE)
                        val funded = pay.fund(listOf(ourDid), MarkKind.ROOM, ownDid = ourDid.takeIf { mailbox != null }, group = false)
                        if (ourDid !in funded.funded) {
                            return GroupCallOpenResult.Failed(if (ourDid in funded.noToken) GroupCallFailure.NEEDS_SUBSCRIPTION else GroupCallFailure.UNAVAILABLE)
                        }
                        paid = true
                        id = UUID.randomUUID().toString()
                    }
                    NackCode.STALE_SESSION -> id = UUID.randomUUID().toString()
                    NackCode.RATE_LIMITED -> return GroupCallOpenResult.Failed(GroupCallFailure.RATE_LIMITED)
                    else -> return GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE)
                }
                ControlResult.TimedOut, ControlResult.ConnectionLost -> Unit
                is ControlResult.NotSent, is ControlResult.Replied -> return GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE)
            }
        }
        return GroupCallOpenResult.Failed(GroupCallFailure.UNAVAILABLE)
    }

    override suspend fun join(room: String, auth: String, pid: String, failed: Int): GroupCallJoinResult = joiner.join(room, auth, pid, failed)

    override suspend fun peek(room: String, auth: String, patient: Boolean): GroupCallPeek = joiner.peek(room, auth, patient)

    override fun hold(room: String) = joiner.hold(room)

    override fun release(room: String) = joiner.release(room)

    private companion object {
        val FEATURES = setOf(MediatorFeature.GCALL)
        const val MAX_ATTEMPTS = 3
        const val SOCKET_WAIT_MS = 10_000L
    }
}
