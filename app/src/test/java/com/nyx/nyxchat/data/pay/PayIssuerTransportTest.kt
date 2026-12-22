package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.domain.pay.Credential
import com.nyx.nyxchat.domain.pay.IssueReply
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class PayIssuerTransportTest {
    private val signature = byteArrayOf(1, 2, 3)
    private val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(signature)

    private suspend fun reply(body: String) = PayIssuerTransport(PayHttp { listOf(PayRoute { PayResponse(200, body) }) }, OnionHosts.NONE, PayIssuerOrigin("https://issuer.test"))
        .post(Credential("code", "value"), "2027-01", byteArrayOf(9))

    @Test
    fun `the date of a 200 is read when it is a date and is absent otherwise`() = runTest {
        listOf(
            "a date" to ("2027-03-01" to LocalDate.of(2027, 3, 1)),
            "missing" to (null to null),
            "malformed" to ("soon" to null),
            "a family slot" to ("0000-00-00" to null),
        ).forEach { (name, case) ->
            val date = case.first?.let { ",\"paid_through\":\"$it\"" }.orEmpty()
            val signed = reply("{\"response\":\"$encoded\"$date}") as IssueReply.Signed
            assertArrayEquals(name, signature, signed.response)
            assertEquals(name, case.second, signed.paidThrough)
        }
    }
}
