package com.nyx.nyxchat.data.tor

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * [OnionHosts]: the format of the onion addresses a build bakes in, the
 * rule `verifyOnionHosts` applies in the build, and [NoOnionDns]. Addresses are real version 3
 * addresses of fixed keys (see [OnionFixtures]); the bad ones differ from them in one place.
 */
class OnionHostsTest {

    private fun reason(raw: String): InvalidOnionHostsException.Reason = assertThrows(raw, InvalidOnionHostsException::class.java) { OnionHosts.parse(raw) }.reason

    // what passes

    @Test
    fun `an empty or blank value is no host, and is not an error`() {
        listOf("", "   ", "\n").forEach { assertTrue(it, OnionHosts.parse(it).isEmpty) }
    }

    @Test
    fun `one address, and a live address with its spare, in order`() {
        assertEquals(listOf(OnionFixtures.LIVE), OnionHosts.parse(OnionFixtures.LIVE).hosts)
        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE), OnionHosts.parse("${OnionFixtures.LIVE},${OnionFixtures.SPARE}").hosts)
    }

    @Test
    fun `blanks around an entry are ignored`() {
        val hosts = OnionHosts.parse("  ${OnionFixtures.LIVE} ,\t${OnionFixtures.SPARE}  ")

        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE), hosts.hosts)
    }

    @Test
    fun `membership is exact`() {
        val hosts = OnionHosts.parse(OnionFixtures.LIVE)

        assertTrue(OnionFixtures.LIVE in hosts)
        assertFalse(OnionFixtures.SPARE in hosts)
        assertFalse("www.${OnionFixtures.LIVE}" in hosts)
        assertFalse(OnionFixtures.LIVE.uppercase() in hosts)
    }

    @Test
    fun `eight addresses pass and the ninth does not`() {
        val eight = (0 until 8).map { onionAddress(ByteArray(32) { _ -> it.toByte() }) }
        assertEquals(8, OnionHosts.parse(eight.joinToString(",")).hosts.size)

        val nine = eight + onionAddress(ByteArray(32) { 99 })
        assertEquals(InvalidOnionHostsException.Reason.TOO_MANY, reason(nine.joinToString(",")))
    }

    // what the build refuses

    @Test
    fun `an entry that is not a version 3 address is refused`() {
        val live = OnionFixtures.LIVE
        listOf(
            "example.com",
            "mediator.nyxchat.co",
            "onion",
            ".onion",
            live.removeSuffix(".onion"),
            "http://$live",
            "ws://$live/ws",
            "$live:80",
            "$live/",
            "$live.",
            "www.$live",
            "x.$live",
            live.uppercase(),
            live.replaceFirstChar { it.uppercaseChar() },
            live.drop(1),
            "a$live",
            live.replace(live.first(), '1'),
            live.replace(live.first(), '8'),
            live.replace(".onion", ".OnIoN"),
            "${live.substring(0, 20)} ${live.substring(21)}",
        ).forEach { bad ->
            assertEquals(bad, InvalidOnionHostsException.Reason.NOT_A_V3_ADDRESS, reason("$bad,${OnionFixtures.SPARE}"))
        }
    }

    @Test
    fun `a version 2 length name and a wrong version byte are refused`() {
        val v2 = "expyuzz4wqqyqhjn.onion"
        val key = ByteArray(32) { 7 }

        assertEquals(InvalidOnionHostsException.Reason.NOT_A_V3_ADDRESS, reason(v2))
        assertEquals(InvalidOnionHostsException.Reason.NOT_A_V3_ADDRESS, reason(onionAddress(key, version = 2)))
    }

    @Test
    fun `one wrong character anywhere in the label breaks the checksum or the alphabet`() {
        val live = OnionFixtures.LIVE
        for (index in 0 until 56) {
            val changed = if (live[index] == 'a') 'b' else 'a'
            val bad = live.substring(0, index) + changed + live.substring(index + 1)
            // Changing the last character moves only unused padding bits of the version byte or the checksum, but every
            // change of the 35 decoded bytes must break the checksum or the version
            val parsed = runCatching { OnionHosts.parse(bad) }
            assertTrue("a change at $index passed", parsed.isFailure)
        }
    }

    @Test
    fun `a checksum computed for another key is refused`() {
        val other = onionAddress(ByteArray(32) { 1 })
        val spliced = other.substring(0, 52) + OnionFixtures.LIVE.substring(52)

        assertEquals(InvalidOnionHostsException.Reason.NOT_A_V3_ADDRESS, reason(spliced))
    }

    @Test
    fun `an empty entry, from a doubled or a trailing comma, is refused`() {
        listOf(",", "${OnionFixtures.LIVE},", ",${OnionFixtures.LIVE}", "${OnionFixtures.LIVE},,${OnionFixtures.SPARE}", "${OnionFixtures.LIVE}, ,${OnionFixtures.SPARE}").forEach {
            assertEquals(it, InvalidOnionHostsException.Reason.EMPTY_ENTRY, reason(it))
        }
    }

    @Test
    fun `a repeated address is refused`() {
        assertEquals(InvalidOnionHostsException.Reason.DUPLICATE, reason("${OnionFixtures.LIVE},${OnionFixtures.LIVE}"))
    }

    @Test
    fun `a refusal and the printed list name no address`() {
        val message = assertThrows(InvalidOnionHostsException::class.java) { OnionHosts.parse("${OnionFixtures.LIVE}x") }.message!!

        assertFalse(message.contains(OnionFixtures.LIVE.take(20)))
        assertEquals("OnionHosts(count=2)", OnionFixtures.hosts.toString())
    }

    // the build's own check

    @Test
    fun `the list this build carries passes the same check`() {
        // BuildConfig is written from the value verifyOnionHosts has already accepted
        OnionHosts.parse(com.nyx.nyxchat.BuildConfig.MEDIATOR_ONION_HOSTS)
    }

    // onion names and DNS

    @Test
    fun `an onion name is any name under onion, in any case, with or without a trailing dot`() {
        listOf("x.onion", "X.ONION", OnionFixtures.LIVE, "a.b.onion", "x.onion.", "onion", "ONION.").forEach {
            assertTrue(it, OnionHosts.isOnionName(it))
        }
        listOf("onion.example", "myonion", "example.com", "notonion", "x.onions", "", "mediator.nyxchat.co").forEach {
            assertFalse(it, OnionHosts.isOnionName(it))
        }
    }

    @Test
    fun `NoOnionDns refuses an onion name without asking the resolver, and hands everything else on`() {
        val asked = mutableListOf<String>()
        val resolver = Dns { name ->
            asked += name
            listOf(InetAddress.getLoopbackAddress())
        }
        val dns = NoOnionDns(resolver)

        assertThrows(UnknownHostException::class.java) { dns.lookup(OnionFixtures.LIVE) }
        assertThrows(UnknownHostException::class.java) { dns.lookup("X.ONION.") }
        assertEquals(emptyList<String>(), asked)
        assertEquals(listOf(InetAddress.getLoopbackAddress()), dns.lookup("mediator.nyxchat.co"))
        assertEquals(listOf("mediator.nyxchat.co"), asked)
    }

    // Sha3256: Android's JCA has none, so the checksum cannot come from MessageDigest

    @Test
    fun `Sha3256 gives the FIPS 202 digests of the empty message and of abc`() {
        assertEquals("a7ffc6f8bf1ed76651c14756a061d662f580ff4de43b49fa82d80a4b80f8434a", Sha3256.digest(ByteArray(0)).toHex())
        assertEquals("3a985da74fe225b2045c172d6bd390bd855f086e3e9d525b46bfe24511431532", Sha3256.digest("abc".toByteArray()).toHex())
    }

    @Test
    fun `Sha3256 agrees with the JDK's SHA3-256 around every block boundary`() {
        val jdk = java.security.MessageDigest.getInstance("SHA3-256")
        val random = java.util.Random(7)
        for (length in 0..300) {
            val input = ByteArray(length).also(random::nextBytes)
            assertEquals("length $length", jdk.digest(input).toHex(), Sha3256.digest(input).toHex())
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** A version 3 address of [key], made as the Tor specification says (rend-spec-v3 section 6). */
    private fun onionAddress(key: ByteArray, version: Int = 3): String {
        val digest = java.security.MessageDigest.getInstance("SHA3-256")
        digest.update(".onion checksum".toByteArray())
        digest.update(key)
        digest.update(version.toByte())
        val bytes = key + digest.digest().copyOfRange(0, 2) + version.toByte()
        val alphabet = "abcdefghijklmnopqrstuvwxyz234567"
        val out = StringBuilder()
        var buffer = 0
        var bits = 0
        bytes.forEach { byte ->
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out.append(alphabet[(buffer shr bits) and 31])
            }
        }
        return "$out.onion"
    }
}
