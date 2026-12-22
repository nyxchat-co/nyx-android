package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.domain.pay.Credential
import com.nyx.nyxchat.domain.pay.IssueReply
import com.nyx.nyxchat.domain.pay.IssueTransport
import com.nyx.nyxchat.domain.pay.PayKeysSource
import org.json.JSONException
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the token issuer answers on the plain network (`PAY_ISSUER_URL`, a host of its own, not the
 * mediator's), without a trailing slash; null when the build names none.
 */
data class PayIssuerOrigin(val url: String?)

/**
 * The keys document, over the routes of [PayHttp]: from the mediator's onion service at `/pay/keys`,
 * and on the plain network from the issuer's own host at `/v1/keys`.
 */
@Singleton
class MediatorPayKeysSource @Inject constructor(
    private val http: PayHttp,
    private val onionHosts: OnionHosts,
    private val origin: PayIssuerOrigin,
) : PayKeysSource {
    override suspend fun fetch(): String? = http.sendFirst(PayRequest(onionHosts.hosts, ONION_PATH, origin.url?.let { it + CLEARNET_PATH }, body = null))?.body

    private companion object {
        const val ONION_PATH = "/pay/keys"
        const val CLEARNET_PATH = "/v1/keys"
    }
}

/**
 * `POST /v1/issue` (`docs/protocols/pay.md`, "Issue"): over Tor to the mediator's own onion service,
 * which hands the path on to the issuer, and on the plain network to the issuer's own host.
 */
@Singleton
class PayIssuerTransport @Inject constructor(
    private val http: PayHttp,
    private val onionHosts: OnionHosts,
    private val origin: PayIssuerOrigin,
) : IssueTransport {
    override suspend fun post(credential: Credential, epoch: String, request: ByteArray): IssueReply {
        val body = JSONObject()
            .put("credential", JSONObject().put("kind", credential.kind).put("value", credential.value))
            .put("epoch", epoch)
            .put("request", Base64.getUrlEncoder().withoutPadding().encodeToString(request))
            .toString()
        val answer = http.send(PayRequest(onionHosts.hosts, ONION_PATH, origin.url?.let { it + CLEARNET_PATH }, body)) ?: return IssueReply.Unreachable
        return try {
            val json = JSONObject(answer.body)
            if (answer.status == 200) {
                IssueReply.Signed(Base64.getUrlDecoder().decode(json.getString("response")), paidThroughOf(json))
            } else {
                IssueReply.Refused(json.optString("error", "unavailable"))
            }
        } catch (e: JSONException) {
            IssueReply.Refused("unavailable")
        } catch (e: IllegalArgumentException) {
            IssueReply.Refused("unavailable")
        }
    }

    /** Optional ("0000-00-00" for a family slot parses as absent): an issuer that does not say it leaves the date unknown, and so does one that says it badly. */
    internal fun paidThroughOf(json: JSONObject): LocalDate? = try {
        json.optString("paid_through").takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
    } catch (e: DateTimeParseException) {
        null
    }

    private companion object {
        const val ONION_PATH = "/pay/v1/issue"
        const val CLEARNET_PATH = "/v1/issue"
    }
}
