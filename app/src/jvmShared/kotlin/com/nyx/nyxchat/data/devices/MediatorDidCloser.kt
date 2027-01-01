package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.devices.CloseAnswer
import com.nyx.nyxchat.domain.devices.CloseResult
import com.nyx.nyxchat.domain.devices.DidCloser
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** `navia/1.0/did-close` (protocol 5.15), on the main connection or on one mailbox's own link, and only where `close/1` is listed. */
@Singleton
class MediatorDidCloser @Inject constructor(
    private val control: MediatorControlClient,
    private val mailboxes: dagger.Lazy<MailboxLinks>,
) : DidCloser {

    override suspend fun close(closings: List<ByteArray>, mailbox: String?): CloseAnswer {
        val members = JSONObject().put("closings", JSONArray(closings.map(Base64Url::encode)))
        val requires = setOf(MediatorFeature.CLOSE)
        val result = if (mailbox == null) {
            control.request(TYPE_DID_CLOSE, requires, members)
        } else {
            mailboxes.get().request(mailbox, TYPE_DID_CLOSE, requires, members, AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS).result
        }
        return answerOf(result, closings.size)
    }

    internal companion object {
        const val TYPE_DID_CLOSE = "https://didcomm.org/navia/1.0/did-close"

        fun answerOf(result: ControlResult, sent: Int): CloseAnswer = when {
            result is ControlResult.Replied -> resultsOf(result.body, sent)
            result is ControlResult.Nacked && result.code == NackCode.RATE_LIMITED -> CloseAnswer.RateLimited(result.retryAfterSeconds)
            result is ControlResult.Nacked && result.code == NackCode.UNAVAILABLE -> CloseAnswer.Unavailable(result.retryAfterSeconds)
            else -> CloseAnswer.NotTaken
        }

        /** The `did-closed` body; a result this app does not know leaves its closing owed. */
        private fun resultsOf(body: String, sent: Int): CloseAnswer = try {
            val json = JSONObject(body)
            val results = json.getJSONArray("results")
            if (results.length() != sent) {
                CloseAnswer.NotTaken
            } else {
                val each = List(sent) {
                    when (results.getString(it)) {
                        "ok" -> CloseResult.OK
                        "invalid" -> CloseResult.INVALID
                        else -> CloseResult.LATER
                    }
                }
                CloseAnswer.Answered(each, json.optLong("retry_after_s").takeIf { it > 0 })
            }
        } catch (e: JSONException) {
            CloseAnswer.NotTaken
        }
    }
}
