package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.domain.pay.Credential
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FamilySlotsTransportTest {
    private val sent = mutableListOf<PayRequest>()

    private suspend fun count(answer: PayResponse?) = FamilySlotsTransport(
        PayHttp {
            listOf(
                PayRoute {
                    sent += it
                    answer
                },
            )
        },
        OnionHosts.NONE,
        PayIssuerOrigin("https://issuer.test"),
    ).count(Credential("play", "token"))

    @Test
    fun `the count is asked with the purchase alone, and only a 200 with a number answers it`() = runTest {
        assertEquals(3, count(PayResponse(200, """{"slots":3}""")))
        with(sent.single()) {
            assertEquals("/pay/v1/family/slots/count", path)
            assertEquals("https://issuer.test/v1/family/slots/count", clearnetUrl)
            assertEquals("""{"credential":{"kind":"play","value":"token"}}""", JSONObject(body!!).toString())
        }

        val refused = listOf(400 to "bad_request", 403 to "not_entitled", 429 to "rate_limited", 503 to "unavailable")
            .map { (status, error) -> PayResponse(status, """{"error":"$error"}""") }
        (refused + listOf(null, PayResponse(404, ""), PayResponse(200, "<html>"))).forEach { assertEquals(it?.body, null, count(it)) }
    }
}
