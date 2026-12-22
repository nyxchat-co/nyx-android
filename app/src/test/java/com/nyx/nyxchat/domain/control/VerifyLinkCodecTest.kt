package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.utils.Base64Url
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The verification link: what it carries, which way it points, and everything it refuses. */
class VerifyLinkCodecTest {

    private val mine = "did:peer:2.Ez6LSmine"
    private val theirs = "did:peer:2.Ez6LStheirs"
    private val payload = ContactFingerprint.linkPayload(mine, theirs)

    @Test
    fun `should carry the fingerprints of both DIDs, the sender first`() {
        val link = VerifyLinkCodec.decode(VerifyLinkCodec.encode(mine, theirs))

        assertNotNull(link)
        assertArrayEquals(ContactFingerprint.fp(mine), link!!.sender)
        assertArrayEquals(ContactFingerprint.fp(theirs), link.receiver)
    }

    @Test
    fun `should point the other way when the DIDs are swapped`() {
        val link = VerifyLinkCodec.decode(VerifyLinkCodec.encode(theirs, mine))!!

        assertArrayEquals(ContactFingerprint.fp(theirs), link.sender)
        assertArrayEquals(ContactFingerprint.fp(mine), link.receiver)
    }

    @Test
    fun `should keep the payload in the fragment, on the invite host and the verify path`() {
        val text = VerifyLinkCodec.encode(mine, theirs)

        assertEquals("https://${InviteLinkCodec.INVITE_HOST}/v#$payload", text)
    }

    @Test
    fun `should name nothing in its description`() {
        assertEquals("VerifyLink", VerifyLinkCodec.decode(VerifyLinkCodec.encode(mine, theirs)).toString())
    }

    @Test
    fun `should refuse another host, scheme, path, port, user info or query`() {
        val host = InviteLinkCodec.INVITE_HOST
        listOf(
            "https://example.org/v#$payload",
            "http://$host/v#$payload",
            "https://$host/i#$payload",
            "https://$host/v/#$payload",
            "https://$host:8443/v#$payload",
            "https://user@$host/v#$payload",
            "https://$host.evil.example/v#$payload",
            "https://$host/v?x=1#$payload",
        ).forEach { assertNull("for $it", VerifyLinkCodec.decode(it)) }
    }

    @Test
    fun `should refuse a missing, short, long or non canonical payload`() {
        val host = InviteLinkCodec.INVITE_HOST
        listOf(
            "https://$host/v",
            "https://$host/v#",
            "https://$host/v#${payload.dropLast(1)}",
            "https://$host/v#${payload}AA",
            "https://$host/v#$payload=",
            "https://$host/v#${payload.replace('-', '+')}!",
            "https://$host/v#" + "A".repeat(500),
        ).forEach { assertNull("for $it", VerifyLinkCodec.decode(it)) }
    }

    @Test
    fun `should refuse another version`() {
        val bytes = Base64Url.decode(payload, 65)!!.also { it[0] = 0x02 }

        assertNull(VerifyLinkCodec.decode("https://${InviteLinkCodec.INVITE_HOST}/v#${Base64Url.encode(bytes)}"))
    }

    @Test
    fun `should refuse text that is not a link without throwing`() {
        listOf("", " ", "not a uri", "https://", "\u0000", "ht tp://x").forEach { assertNull("for '$it'", VerifyLinkCodec.decode(it)) }
    }

    @Test
    fun `should find a link among the words of a shared text, and nothing in other text`() {
        val link = VerifyLinkCodec.encode(mine, theirs)

        assertTrue(VerifyLinkCodec.appearsIn(link))
        assertTrue(VerifyLinkCodec.appearsIn("Open this link in Nyx to verify our chat: $link"))
        assertTrue(VerifyLinkCodec.appearsIn("see ($link)."))
        assertFalse(VerifyLinkCodec.appearsIn("https://${InviteLinkCodec.INVITE_HOST}/v#short"))
        assertFalse(VerifyLinkCodec.appearsIn("nothing here"))
        assertFalse(VerifyLinkCodec.appearsIn(""))
    }

    @Test
    fun `should recognise a link that reaches the verification page in any spelling`() {
        val host = InviteLinkCodec.INVITE_HOST
        listOf(
            "https://$host/v#$payload",
            "HTTPS://$host/v#$payload",
            "Https://${host.uppercase()}/v#$payload",
            "http://$host/v#$payload",
            "https://$host/v",
            "https://$host/v#garbage",
        ).forEach { assertTrue(it, VerifyLinkCodec.pointsAtVerification(it)) }
    }

    @Test
    fun `should not take any other link for a verification link`() {
        val host = InviteLinkCodec.INVITE_HOST
        listOf(
            "https://$host/i#$payload",
            "https://example.com/v#$payload",
            "https://$host.evil.example/v#$payload",
            "https://$host@evil.example/v#$payload",
            "ftp://$host/v#$payload",
            "https://example.com/page",
        ).forEach { assertFalse(it, VerifyLinkCodec.pointsAtVerification(it)) }
    }

    @Test
    fun `should count an address it cannot parse that names the host as a verification link`() {
        assertTrue(VerifyLinkCodec.pointsAtVerification("https://${InviteLinkCodec.INVITE_HOST}/v#a b"))
        assertFalse(VerifyLinkCodec.pointsAtVerification("https://example.com/v#a b"))
    }
}
