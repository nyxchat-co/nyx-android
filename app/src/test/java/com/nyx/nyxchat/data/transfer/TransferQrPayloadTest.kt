package com.nyx.nyxchat.data.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.Base64

class TransferQrPayloadTest {
    private val now = 1_000_000L

    private fun endpoint(ip: String, port: Int = 40_000) = TransferEndpoint(InetAddress.getByAddress(ip.split('.').map { it.toInt().toByte() }.toByteArray()) as java.net.Inet4Address, port)

    private fun payload(addrs: List<TransferEndpoint> = listOf(endpoint("192.168.1.20")), exp: Long = now + 120_000) = TransferQrPayload(addrs, ByteArray(32) { 1 }, ByteArray(16) { 2 }, ByteArray(16) { 3 }, exp)

    private fun raw(json: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    private val pk = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
    private val sid = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16))

    private fun json(addrs: String = "\"10.0.0.2:5000\"", exp: Long = now + 1000, extra: String = "", pkv: String = pk, v: Int = 1) = """{"v":$v,"addrs":[$addrs],"pk":"$pkv","sid":"$sid","psk":"$sid","exp":$exp$extra}"""

    @Test
    fun roundTrips() {
        val original = payload(listOf(endpoint("192.168.1.20", 1234), endpoint("10.1.2.3", 55)))
        val parsed = TransferQrPayload.parse(original.encode(), now, AddressPolicy.PrivateLan)
        assertNotNull(parsed)
        parsed!!
        assertEquals(original.addrs, parsed.addrs)
        assertArrayEquals(original.pk, parsed.pk)
        assertArrayEquals(original.sid, parsed.sid)
        assertArrayEquals(original.psk, parsed.psk)
        assertEquals(original.expMillis, parsed.expMillis)
    }

    @Test
    fun refusesExpired() {
        assertNull(TransferQrPayload.parse(payload(exp = now + 120_000).encode(), now + 120_000 + TransferQrPayload.SKEW_MILLIS, AddressPolicy.PrivateLan))
        assertNotNull(TransferQrPayload.parse(payload(exp = now + 120_000).encode(), now + 120_000 + TransferQrPayload.SKEW_MILLIS - 1, AddressPolicy.PrivateLan))
    }

    @Test
    fun toleratesClockSkewBothWays() {
        // new phone's clock 5 minutes ahead: the code looks expired but is within the skew
        assertNotNull(TransferQrPayload.parse(payload(exp = now + 120_000).encode(), now + 300_000, AddressPolicy.PrivateLan))
        // new phone's clock 5 minutes behind: the code looks long-lived but is within the skew
        assertNotNull(TransferQrPayload.parse(payload(exp = now + 120_000).encode(), now - 300_000, AddressPolicy.PrivateLan))
    }

    @Test
    fun refusesAnExpiryFarInTheFuture() {
        assertNull(TransferQrPayload.parse(payload(exp = now + 3_600_000).encode(), now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse(payload(exp = now + TransferQrPayload.MAX_LIFETIME_MILLIS + TransferQrPayload.SKEW_MILLIS + 1).encode(), now, AddressPolicy.PrivateLan))
    }

    @Test
    fun refusesPublicAndLoopbackAddresses() {
        for (ip in listOf("8.8.8.8", "127.0.0.1", "172.32.0.1", "172.15.0.1", "100.64.0.1", "0.0.0.0", "255.255.255.255", "169.253.1.1", "224.0.0.1")) {
            val qr = payload(listOf(endpoint(ip))).encode()
            assertNull(ip, TransferQrPayload.parse(qr, now, AddressPolicy.PrivateLan))
        }
    }

    @Test
    fun oneBadAddressRefusesTheWholePayload() {
        val qr = payload(listOf(endpoint("192.168.1.2"), endpoint("8.8.8.8"))).encode()
        assertNull(TransferQrPayload.parse(qr, now, AddressPolicy.PrivateLan))
    }

    @Test
    fun acceptsEveryPrivateAndLinkLocalRange() {
        for (ip in listOf("10.0.0.1", "10.255.255.254", "172.16.0.1", "172.31.255.1", "192.168.0.1", "169.254.7.7", "172.20.10.1")) {
            assertTrue(ip, AddressPolicy.PrivateLan.allows(endpoint(ip).address))
        }
        assertFalse(AddressPolicy.PrivateLan.allows(endpoint("127.0.0.1").address))
    }

    @Test
    fun refusesMoreThanEightAddressesAndNone() {
        val nine = (1..9).map { endpoint("192.168.1.$it") }
        assertNull(TransferQrPayload.parse(payload(nine).encode(), now, AddressPolicy.PrivateLan))
        val eight = (1..8).map { endpoint("192.168.1.$it") }
        assertNotNull(TransferQrPayload.parse(payload(eight).encode(), now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse(raw(json(addrs = "")), now, AddressPolicy.PrivateLan))
    }

    @Test
    fun refusesOversizedAndMalformedInput() {
        assertNull(TransferQrPayload.parse("A".repeat(5000), now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse("", now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse("%%%not base64%%%", now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse(raw("[]"), now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse(raw(json() + " trailing"), now, AddressPolicy.PrivateLan))
        // a good payload parses, so the refusals above are about their content
        assertNotNull(TransferQrPayload.parse(raw(json()), now, AddressPolicy.PrivateLan))
    }

    @Test
    fun refusesWrongFieldSizesVersionAndUnknownFields() {
        val longPk = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(33))
        assertNull(TransferQrPayload.parse(raw(json(pkv = longPk)), now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse(raw(json(v = 2)), now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse(raw(json(extra = ",\"x\":1")), now, AddressPolicy.PrivateLan))
        assertNull(TransferQrPayload.parse(raw(json(addrs = "\"10.0.0.2:5000\"," + "\"" + "9".repeat(300) + "\"")), now, AddressPolicy.PrivateLan))
    }

    @Test
    fun refusesMalformedAddresses() {
        for (a in listOf("10.0.0.2", "10.0.0.2:0", "10.0.0.2:65536", "10.0.0.2:-1", "10.0.0.256:5", "010.0.0.2:5", "10.0.0:5", "localhost:5", "[::1]:5", "10.0.0.2:5:6", "10.0.0.2: 5")) {
            assertNull(a, TransferQrPayload.parse(raw(json(addrs = "\"$a\"")), now, AddressPolicy.PrivateLan))
        }
    }

    @Test
    fun toStringHidesEverything() {
        val text = payload().toString()
        assertFalse(text.contains("192.168"))
        assertFalse(text.contains("AQEB"))
    }
}
