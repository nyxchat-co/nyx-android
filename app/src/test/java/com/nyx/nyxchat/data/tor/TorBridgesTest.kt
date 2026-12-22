package com.nyx.nyxchat.data.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** [TorBridgeSetting] and [TorBridgePlan]: which lines and which transports each setting asks for. */
class TorBridgesTest {

    private val builtin = listOf("Bridge snowflake 192.0.2.3:80 FP")
    private val fp = "1".repeat(40)

    @Test
    fun `none asks for no line and no transport`() {
        val plan = TorBridgePlan.of(TorBridgeSetting.None) { builtin }

        assertEquals(emptyList<String>(), plan.bridgeLines)
        assertEquals(emptyList<String>(), plan.transports)
    }

    @Test
    fun `snowflake asks for the built-in lines and the snowflake transport`() {
        val plan = TorBridgePlan.of(TorBridgeSetting.Snowflake) { builtin }

        assertEquals(builtin, plan.bridgeLines)
        assertEquals(listOf("snowflake"), plan.transports)
    }

    @Test
    fun `webtunnel asks for the pasted lines and the webtunnel transport`() {
        val plan = TorBridgePlan.of(TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)) { error("the built-in lines are not asked for") }

        assertEquals(listOf(OnionFixtures.WEBTUNNEL_LINE), plan.bridgeLines)
        assertEquals(listOf("webtunnel"), plan.transports)
    }

    @Test
    fun `a webtunnel line may omit the Bridge word, and the case of it does not matter`() {
        val lines = TorBridgeSetting.Webtunnel.parse(
            "webtunnel 192.0.2.5:443 $fp url=https://a.invalid/x\nbridge webtunnel 192.0.2.6:443 $fp url=https://b.invalid/y",
        ).lines

        assertEquals(2, lines.size)
    }

    @Test
    fun `blank lines are skipped and each line is trimmed`() {
        val lines = TorBridgeSetting.Webtunnel.parse("\n\n   Bridge webtunnel 192.0.2.5:443 $fp  \n\t\n").lines

        assertEquals(listOf("Bridge webtunnel 192.0.2.5:443 $fp"), lines)
    }

    @Test
    fun `a line of another transport is refused, obfs4 and meek included`() {
        listOf(
            "Bridge obfs4 192.0.2.5:443 $fp cert=x iat-mode=0",
            "obfs4 192.0.2.5:443 $fp",
            "Bridge meek_lite 192.0.2.5:443 $fp url=https://x.invalid/",
            "Bridge snowflake 192.0.2.5:443 $fp",
            "192.0.2.5:443 $fp",
            "Bridge 192.0.2.5:443 $fp",
            "Bridge",
            "webtunnels 192.0.2.5:443 $fp",
            "WebTunnel 192.0.2.5:443 $fp",
        ).forEach { line ->
            assertThrows(line, InvalidBridgeLineException::class.java) { TorBridgeSetting.Webtunnel.parse(line) }
        }
    }

    @Test
    fun `a webtunnel line needs a host and port and one RSA fingerprint, and takes an Ed25519 id and settings`() {
        val ed = "A".repeat(43)
        listOf(
            "webtunnel 192.0.2.5:443 $fp",
            "webtunnel [2001:db8::1]:443 $fp url=https://a.invalid/x ver=0.0.3",
            "Bridge webtunnel example.invalid:443 $$fp $ed url=https://a.invalid/x",
            "webtunnel 192.0.2.5:443 ${"f".repeat(40)} url=https://a.invalid/x",
        ).forEach { line ->
            assertEquals(line, listOf(line), TorBridgeSetting.Webtunnel.parse(line).lines)
        }
    }

    @Test
    fun `a webtunnel line that is cut short is refused`() {
        listOf(
            "webtunnel",
            "Bridge webtunnel",
            "webtunnel 192.0.2.1:443",
            "webtunnel [2001:db8::1]:443",
            "webtunnel 192.0.2.1:443 url=https://a.invalid/x",
            "webtunnel 192.0.2.1 $fp",
            "webtunnel 192.0.2.1:0 $fp",
            "webtunnel 192.0.2.1:70000 $fp",
            "webtunnel :443 $fp",
            "webtunnel [2001:db8::1:443 $fp",
            "webtunnel 192.0.2.1:443 ${"1".repeat(39)}",
            "webtunnel 192.0.2.1:443 $fp $fp",
            "webtunnel 192.0.2.1:443 $fp ${"A".repeat(43)} ${"B".repeat(43)}",
            "webtunnel 192.0.2.1:443 $fp url=https://a.invalid/x stray",
            "webtunnel 192.0.2.1:443 $fp =novalue",
        ).forEach { line ->
            assertThrows(line, InvalidBridgeLineException::class.java) { TorBridgeSetting.Webtunnel.parse(line) }
        }
    }

    @Test
    fun `a text with one refused line among good ones is refused whole`() {
        assertThrows(InvalidBridgeLineException::class.java) {
            TorBridgeSetting.Webtunnel.parse("${OnionFixtures.WEBTUNNEL_LINE}\nBridge obfs4 192.0.2.5:443 $fp")
        }
    }

    @Test
    fun `an empty text, control characters and non-ASCII are refused`() {
        listOf("", "   \n  ", "Bridge webtunnel 192.0.2.5:443 $fp\u0000", "Bridge webtunnel 192.0.2.5:443 $fp\u001b[0m", "Bridge webtunnel 192.0.2.5:443 $fp é").forEach { text ->
            assertThrows(InvalidBridgeLineException::class.java) { TorBridgeSetting.Webtunnel.parse(text) }
        }
    }

    @Test
    fun `the size limits of navia-tor hold, 32 lines and 4096 characters, and the one past each is refused`() {
        val line = "Bridge webtunnel 192.0.2.5:443 $fp"
        assertEquals(32, TorBridgeSetting.Webtunnel.parse(List(32) { line }.joinToString("\n")).lines.size)
        assertThrows(InvalidBridgeLineException::class.java) { TorBridgeSetting.Webtunnel.parse(List(33) { line }.joinToString("\n")) }

        val padded = "$line url=" + "a".repeat(4096 - line.length - " url=".length)
        assertEquals(4096, padded.length)
        assertEquals(1, TorBridgeSetting.Webtunnel.parse(padded).lines.size)
        assertThrows(InvalidBridgeLineException::class.java) { TorBridgeSetting.Webtunnel.parse(padded + "a") }
    }

    @Test
    fun `a refusal never repeats the line`() {
        val message = assertThrows(InvalidBridgeLineException::class.java) { TorBridgeSetting.Webtunnel.parse("Bridge obfs4 198.51.100.77:443 SECRETFP") }.message!!

        assertEquals(false, message.contains("198.51.100.77") || message.contains("SECRETFP"))
    }
}
