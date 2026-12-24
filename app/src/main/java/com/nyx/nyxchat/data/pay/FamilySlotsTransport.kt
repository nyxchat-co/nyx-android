package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.domain.pay.Credential
import com.nyx.nyxchat.domain.pay.SlotsReply
import com.nyx.nyxchat.domain.pay.SlotsTransport
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `POST /v1/family/slots` and its `/count` over the routes of [PayHttp], the same as an issue: over Tor to the mediator's
 * onion service, which hands the path on, and on the plain network to the issuer's own host. The family
 * purchase is the credential; beside it a replacement carries the hashes of the codes, and the count nothing.
 */
@Singleton
class FamilySlotsTransport @Inject constructor(
    private val http: PayHttp,
    private val onionHosts: OnionHosts,
    private val origin: PayIssuerOrigin,
) : SlotsTransport {
    override suspend fun replace(purchase: Credential, hashes: List<String>): SlotsReply {
        val answer = post(PATH, body(purchase).put("slots", JSONArray(hashes))) ?: return SlotsReply.UNREACHABLE
        if (answer.status == 200) return SlotsReply.OK
        val error = try {
            JSONObject(answer.body).optString("error")
        } catch (e: JSONException) {
            ""
        }
        return when (error) {
            "not_entitled" -> SlotsReply.NOT_ENTITLED
            "bad_request" -> SlotsReply.REJECTED
            else -> SlotsReply.UNREACHABLE
        }
    }

    override suspend fun count(purchase: Credential): Int? {
        val answer = post("$PATH/count", body(purchase))?.takeIf { it.status == 200 } ?: return null
        return try {
            JSONObject(answer.body).getInt("slots")
        } catch (e: JSONException) {
            null
        }
    }

    private fun body(purchase: Credential) = JSONObject().put("credential", JSONObject().put("kind", purchase.kind).put("value", purchase.value))

    private suspend fun post(path: String, body: JSONObject): PayResponse? = http.send(PayRequest(onionHosts.hosts, "/pay$path", origin.url?.let { it + path }, body.toString()))

    private companion object {
        const val PATH = "/v1/family/slots"
    }
}
