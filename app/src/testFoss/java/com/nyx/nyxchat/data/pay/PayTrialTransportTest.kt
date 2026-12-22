package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.domain.pay.FamilySlots
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PayTrialTransportTest {
    private val h = FamilySlots.hashHex("code-of-this-install")

    @Test
    fun `the request carries the hash and the nonce and nothing else, to the onion path and the plain path`() = runTest {
        val seen = mutableListOf<PayRequest>()
        val http = PayHttp {
            listOf(
                PayRoute { request ->
                    seen += request
                    PayResponse(204, "")
                },
            )
        }
        val sent = PayTrialTransport(http, OnionHosts.NONE, PayIssuerOrigin("https://pay.example")).post(h, 41)

        assertEquals(TrialReply.Started, sent)
        val request = seen.single()
        assertEquals("/pay/v1/trial", request.path)
        assertEquals("https://pay.example/v1/trial", request.clearnetUrl)
        val body = JSONObject(request.body!!)
        assertEquals(setOf("h", "nonce"), body.keys().asSequence().toSet())
        assertEquals(h, body.getString("h"))
        assertEquals(41L, body.getLong("nonce"))
    }

    @Test
    fun `the answers of the issuer read as a reply`() = runTest {
        listOf(
            PayResponse(204, "") to TrialReply.Started,
            PayResponse(404, "") to TrialReply.Gone,
            PayResponse(400, """{"error":"bad_request","pow_bits":24}""") to 24,
            PayResponse(400, """{"error":"bad_request"}""") to TrialReply.Later,
            PayResponse(400, "not json") to TrialReply.Later,
            PayResponse(429, """{"error":"rate_limited"}""") to TrialReply.Later,
            PayResponse(503, "") to TrialReply.Later,
            null to TrialReply.Later,
        ).forEach { (answer, expected) ->
            val transport = PayTrialTransport(PayHttp { listOf(PayRoute { answer }) }, OnionHosts.NONE, PayIssuerOrigin(null))

            val reply = transport.post(h, 1)

            if (expected is Int) {
                assertEquals("$answer", expected, (reply as TrialReply.MoreWork).bits)
            } else {
                assertEquals("$answer", expected, reply)
            }
        }
    }
}
