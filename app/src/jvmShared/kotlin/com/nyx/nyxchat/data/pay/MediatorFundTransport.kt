package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.pay.FundItem
import com.nyx.nyxchat.domain.pay.FundReply
import com.nyx.nyxchat.domain.pay.FundTransport
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxDids
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `fund` frames (`docs/protocols/pay.md`, "Fund"): on the main connection, which must list `pay/1`, or,
 * for a mailbox DID, on that mailbox's own link and never on another socket. A mailbox's link that is down is not dialled for one.
 */
@Singleton
class MediatorFundTransport internal constructor(
    private val control: MediatorControlClient,
    private val mailboxes: MailboxLinks,
    private val mailboxDids: MailboxDids,
    private val clock: () -> Long,
) : FundTransport {
    @Inject
    constructor(control: MediatorControlClient, mailboxes: MailboxLinks, mailboxDids: MailboxDids) : this(control, mailboxes, mailboxDids, System::currentTimeMillis)

    override suspend fun isMailbox(did: String): Boolean = mailboxDids.isMailboxOrUnknown(did)

    override fun sessionEpoch(via: String?): String? {
        val session = if (via == null) control.connection.value?.session else mailboxes.session(via)
        return session?.pay?.epochAt(clock())
    }

    override suspend fun fund(items: List<FundItem>, via: String?): FundReply {
        if (via != null) return if (mailboxes.isUp(via)) send(items, via) else FundReply.NotSent
        // A mailbox DID is marked on its own link only: here it is answered "gone", and its token is not written
        val allowed = mailboxDids.withoutMailboxes(items.map { it.did }).toSet()
        val kept = items.filter { it.did in allowed }
        if (kept.size == items.size) return send(items, null)
        if (kept.isEmpty()) return FundReply.Results(items.map { GONE })
        val reply = send(kept, null)
        if (reply !is FundReply.Results) return reply
        if (reply.words.size != kept.size) return FundReply.Unavailable
        val words = reply.words.iterator()
        return FundReply.Results(items.map { if (it.did in allowed) words.next() else GONE })
    }

    private suspend fun send(items: List<FundItem>, mailbox: String?): FundReply {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val entries = JSONArray()
        items.forEach { entries.put(JSONObject().put("did", it.did).put("kind", it.kind.wire).put("token", encoder.encodeToString(it.token))) }
        val members = JSONObject().put("items", entries)
        val result = if (mailbox != null) {
            mailboxes.request(mailbox, TYPE_FUND, setOf(MediatorFeature.PAY), members, AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS).result
        } else {
            control.request(TYPE_FUND, setOf(MediatorFeature.PAY), members)
        }
        if (result !is ControlResult.Replied || result.type != TYPE_FUNDED) {
            DiagLog.event(DiagCode.PAY_FUND, DiagKey.OUTCOME to 1, DiagKey.ERR to if (result is ControlResult.Nacked) 1 + result.code.ordinal else 0)
            return when {
                result is ControlResult.NotSent -> FundReply.NotSent
                result is ControlResult.Nacked && result.code == NackCode.RATE_LIMITED -> FundReply.RateLimited
                else -> FundReply.Unavailable
            }
        }
        return try {
            val words = JSONObject(result.body).getJSONArray("results")
            FundReply.Results((0 until words.length()).map { words.getString(it) })
        } catch (e: JSONException) {
            DiagLog.event(DiagCode.PAY_FUND, DiagKey.OUTCOME to 2, DiagKey.ERR to 0)
            FundReply.Unavailable
        }
    }

    private companion object {
        const val TYPE_FUND = "https://didcomm.org/navia/1.0/fund"
        const val TYPE_FUNDED = "https://didcomm.org/navia/1.0/funded"
        const val GONE = "gone"
    }
}
