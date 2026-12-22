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
 * `POST /v1/family/slots` over the routes of [PayHttp], the same as an issue: over Tor to the mediator's
 * onion service, which hands the path on, and on the plain network to the issuer's own host. The family
 * purchase is the credential; the request carries the hashes of the codes and nothing else.
 */
@Singleton
class FamilySlotsTransport @Inject constructor(
    private val http: PayHttp,
    private val onionHosts: OnionHosts,
    private val origin: PayIssuerOrigin,
) : SlotsTransport {
    override suspend fun replace(purchase: Credential, hashes: List<String>): SlotsReply {
        val body = JSONObject()
            .put("credential", JSONObject().put("kind", purchase.kind).put("value", purchase.value))
            .put("slots", JSONArray(hashes))
            .toString()
        val answer = http.send(PayRequest(onionHosts.hosts, ONION_PATH, origin.url?.let { it + CLEARNET_PATH }, body)) ?: return SlotsReply.UNREACHABLE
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

    private companion object {
        const val ONION_PATH = "/pay/v1/family/slots"
        const val CLEARNET_PATH = "/v1/family/slots"
    }
}
