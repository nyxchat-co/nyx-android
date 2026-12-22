package com.nyx.nyxchat.domain.invite

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.utils.MEDIATOR_DID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/** Robolectric supplies a working `org.json`, which the codec validates the payload with. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class InviteLinkCodecTest {

    private val qr = """{"did":"did:peer:2.EzScannedContact","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"Bojana"}"""

    private fun link(payload: String, host: String = InviteLinkCodec.INVITE_HOST, path: String = "/i") = "https://$host$path#$payload"

    private fun b64(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

    @Test
    fun `a link round-trips to the exact QR payload`() {
        val url = InviteLinkCodec.encode(qr)

        assertTrue(url.startsWith("https://${InviteLinkCodec.INVITE_HOST}/i#"))
        assertEquals(qr, InviteLinkCodec.decode(url))
    }

    @Test
    fun `a real-size code with the keys and the kem fingerprint round-trips as a fragment of 892 characters`() {
        val did = "did:peer:2.Ez6LS" + "a".repeat(414)
        val code = """{"did":"$did","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"Bojana","rk":${com.nyx.nyxchat.TEST_PEER_BUNDLE.inviteKeys().encoded()}}"""

        val url = InviteLinkCodec.encode(code)

        assertEquals(892, url.substringAfter('#').length)
        assertTrue(url.substringAfter('#').length < InviteLinkCodec.MAX_FRAGMENT_LENGTH)
        assertEquals(code, InviteLinkCodec.decode(url))
    }

    @Test
    fun `another host or path is refused`() {
        assertNull(InviteLinkCodec.decode(link(b64(qr), host = "evil.example")))
        assertNull(InviteLinkCodec.decode(link(b64(qr), host = "${InviteLinkCodec.INVITE_HOST}.evil.example")))
        assertNull(InviteLinkCodec.decode(link(b64(qr), path = "/x")))
        assertNull(InviteLinkCodec.decode(link(b64(qr), path = "/i/extra")))
        assertNull(InviteLinkCodec.decode(link(b64(qr), path = "/ignore")))
        assertNull(InviteLinkCodec.decode("http://${InviteLinkCodec.INVITE_HOST}/i#${b64(qr)}"))
        assertNull(InviteLinkCodec.decode("https://user@${InviteLinkCodec.INVITE_HOST}/i#${b64(qr)}"))
        assertNull(InviteLinkCodec.decode("https://${InviteLinkCodec.INVITE_HOST}:8443/i#${b64(qr)}"))
    }

    @Test
    fun `a query string is ignored`() {
        assertEquals(qr, InviteLinkCodec.decode("https://${InviteLinkCodec.INVITE_HOST}/i?fbclid=x&utm_source=y#${b64(qr)}"))
    }

    @Test
    fun `a link with no fragment or an empty one is refused`() {
        assertNull(InviteLinkCodec.decode("https://${InviteLinkCodec.INVITE_HOST}/i"))
        assertNull(InviteLinkCodec.decode("https://${InviteLinkCodec.INVITE_HOST}/i#"))
    }

    @Test
    fun `a payload that is not base64url is refused`() {
        assertNull(InviteLinkCodec.decode(link("not base64 !!")))
        assertNull(InviteLinkCodec.decode(link("a+b/c=")))
    }

    @Test
    fun `a fragment over 4096 characters is refused`() {
        assertNull(InviteLinkCodec.decode(link("A".repeat(InviteLinkCodec.MAX_FRAGMENT_LENGTH + 1))))
    }

    @Test
    fun `a payload that is not JSON or lacks a string field is refused`() {
        assertNull(InviteLinkCodec.decode(link(b64("hello"))))
        assertNull(InviteLinkCodec.decode(link(b64("""{"did":"d","nonce":"n"}"""))))
        assertNull(InviteLinkCodec.decode(link(b64("""{"did":"d","nonce":"n","name":5}"""))))
        assertNull(InviteLinkCodec.decode(link(b64("""{"did":"d","nonce":null,"name":"x"}"""))))
        assertNull(InviteLinkCodec.decode(""))
        assertNull(InviteLinkCodec.decode("\u0000 ::"))
    }

    @Test
    fun `a realistic invite, with a pairwise did the size of a real one, round-trips`() {
        // A did:peer:2 with an authentication key, an agreement key and a DIDComm service whose
        // routing key is the mediator's own did, as the app builds them.
        val key = "z6Mk" + "q".repeat(44)
        val service = """{"t":"dm","s":{"uri":"https://mediator.nyxchat.co","a":["didcomm/v2"],"r":["$MEDIATOR_DID"]}}"""
        val did = "did:peer:2.Ez$key.Vz$key.S${b64(service)}"
        val json = """{"did":"$did","nonce":"9f86d081884c7d659a2feaa0c55ad015","name":"${"N".repeat(64)}"}"""

        val url = InviteLinkCodec.encode(json)

        assertTrue("invite is ${json.length} characters", json.length in 600..1300)
        assertTrue("${url.length} characters", url.length <= InviteLinkCodec.MAX_FRAGMENT_LENGTH)
        assertEquals(json, InviteLinkCodec.decode(url))
    }
}
