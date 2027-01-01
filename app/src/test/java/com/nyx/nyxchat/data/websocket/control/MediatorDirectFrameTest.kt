package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for [MediatorDirectFrame]: the session of the connection AUTH's ACK, the mediator's NACK and
 * the `request_id` of a content reply, read from the body text the FFI hands over
 * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). The fixtures are the mediator's own (`tests/control_plane.rs`).
 *
 * Robolectric supplies the real `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MediatorDirectFrameTest {

    private companion object {
        const val NONCE = "nxOV5L-Q5IU1RQVVwZqaVg"

        /** 65 bytes of a P-256 point in base64url without padding. */
        val VAPID = "B" + "v".repeat(86)
        const val AUTH_ID = "0a7c9e43-6d54-4e3f-9a0e-8f6b2c1d4e5f"
    }

    private fun ackBody(session: String) = """{"ids":["$AUTH_ID"],"session":$session}"""

    // session

    @Test
    fun `should read the nonce and features when the AUTH ACK carries the design's session`() {
        val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":["blob/1","push/1","hint/1"]}"""))

        assertEquals(NONCE, session?.nonce)
        assertEquals(setOf(MediatorFeature.BLOB, MediatorFeature.PUSH), session?.features)
    }

    @Test
    fun `should read every feature of the registry`() {
        val session = MediatorDirectFrame.sessionOf(
            ackBody("""{"nonce":"$NONCE","features":["blob/1","call/2","ice-servers/1","gcall/1","push/1","unifiedpush/1","prekey/1","slot/1","pay/1","close/1","wakelog/1"],"vapid":"$VAPID"}"""),
        )

        assertEquals(MediatorFeature.entries.toSet(), session?.features)
        assertEquals(VAPID, session?.vapid)
    }

    @Test
    fun `should read the VAPID key of a session that lists unifiedpush-1`() {
        val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":["push/1","unifiedpush/1"],"vapid":"$VAPID"}"""))

        assertEquals(VAPID, session?.vapid)
    }

    @Test
    fun `should read no VAPID key from a session that does not list unifiedpush-1`() {
        val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":["push/1"],"vapid":"$VAPID"}"""))

        assertNull(session?.vapid)
    }

    @Test
    fun `should read no VAPID key that is missing, the wrong length, not base64url or not a string`() {
        listOf(
            "",
            ""","vapid":"${VAPID.dropLast(1)}"""",
            ""","vapid":"$VAPID="""",
            ""","vapid":"${"+".repeat(87)}"""",
            ""","vapid":123""",
            ""","vapid":null""",
        ).forEach { member ->
            val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":["push/1","unifiedpush/1"]$member}"""))

            assertNull(member, session?.vapid)
            assertEquals(member, setOf(MediatorFeature.PUSH, MediatorFeature.UNIFIED_PUSH), session?.features)
        }
    }

    @Test
    fun `should keep the VAPID key out of the session's string form`() {
        val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":["unifiedpush/1"],"vapid":"$VAPID"}"""))

        assertEquals(false, session.toString().contains(VAPID))
    }

    @Test
    fun `should report no session when the ACK has only ids`() {
        assertNull(MediatorDirectFrame.sessionOf("""{"ids":["$AUTH_ID"]}"""))
    }

    @Test
    fun `should list no feature when features is empty, as navia-server 1_2_8 sends`() {
        val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":[]}"""))

        assertEquals(NONCE, session?.nonce)
        assertEquals(emptySet<MediatorFeature>(), session?.features)
    }

    @Test
    fun `should list no feature when features is absent or not an array`() {
        listOf("""{"nonce":"$NONCE"}""", """{"nonce":"$NONCE","features":"blob/1"}""", """{"nonce":"$NONCE","features":null}""").forEach { raw ->
            val session = MediatorDirectFrame.sessionOf(ackBody(raw))
            assertEquals(raw, NONCE, session?.nonce)
            assertEquals(raw, emptySet<MediatorFeature>(), session?.features)
        }
    }

    @Test
    fun `should skip unknown feature names and entries that are not strings`() {
        val session = MediatorDirectFrame.sessionOf(
            ackBody("""{"nonce":"$NONCE","features":["teapot/1","BLOB/1",1,null,{"push/1":true},["call/2"],"call/2"]}"""),
        )

        assertEquals(setOf(MediatorFeature.CALL), session?.features)
    }

    @Test
    fun `should report no session when session is not an object`() {
        listOf("\"$NONCE\"", "null", "[]", "1", "true").forEach { raw ->
            assertNull(raw, MediatorDirectFrame.sessionOf(ackBody(raw)))
        }
    }

    @Test
    fun `should report no session when the nonce is missing, blank, not a string or outside 1 to 128 printable ASCII characters`() {
        listOf(
            """{"features":["blob/1"]}""",
            """{"nonce":"","features":["blob/1"]}""",
            """{"nonce":"   ","features":["blob/1"]}""",
            """{"nonce":12345,"features":["blob/1"]}""",
            """{"nonce":null,"features":["blob/1"]}""",
            """{"nonce":"${"a".repeat(129)}","features":["blob/1"]}""",
            """{"nonce":"tab\tinside","features":["blob/1"]}""",
            """{"nonce":"café","features":["blob/1"]}""",
        ).forEach { raw ->
            assertNull(raw, MediatorDirectFrame.sessionOf(ackBody(raw)))
        }
    }

    @Test
    fun `should take a nonce of exactly 128 printable ASCII characters as it is`() {
        val nonce = "!" + "~".repeat(126) + "A"

        assertEquals(nonce, MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$nonce","features":[]}"""))?.nonce)
    }

    @Test
    fun `should report no session for a body that is not a JSON object`() {
        listOf("", "   ", "not json", "[]", "\"text\"").forEach { raw ->
            assertNull(raw, MediatorDirectFrame.sessionOf(raw))
        }
    }

    @Test
    fun `should keep the nonce out of the session's text`() {
        val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":["push/1"]}""")) ?: error("no session")

        assertFalse(session.toString().contains(NONCE))
        assertFalse(MediatorConnection(id = 7, session = session).toString().contains(NONCE))
        assertTrue(session.toString().contains("push/1"))
    }

    // min_client

    @Test
    fun `should read min_client of the session as a whole number`() {
        val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":[],"min_client":57}"""))

        assertEquals(57L, session?.minClient)
    }

    @Test
    fun `should read min_client up to the u32 maximum`() {
        assertEquals(4_294_967_295L, MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","min_client":4294967295}"""))?.minClient)
        assertEquals(0L, MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","min_client":4294967296}"""))?.minClient)
    }

    @Test
    fun `should read a missing or untrustworthy min_client as 0, which asks for no build`() {
        assertEquals(0L, MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE"}"""))?.minClient)
        listOf("-1", "1.5", "57.0", "\"57\"", "null", "true", "[57]", "99999999999999999999").forEach { raw ->
            val session = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","min_client":$raw}"""))
            assertEquals(raw, 0L, session?.minClient)
        }
    }

    @Test
    fun `should read recommended_client and latest_client like min_client, a bad one as 0`() {
        val cases = listOf(
            """{"nonce":"$NONCE","min_client":5,"recommended_client":7,"latest_client":9}""" to Triple(5L, 7L, 9L),
            """{"nonce":"$NONCE"}""" to Triple(0L, 0L, 0L),
            """{"nonce":"$NONCE","recommended_client":4294967295,"latest_client":4294967296}""" to Triple(0L, 4_294_967_295L, 0L),
            """{"nonce":"$NONCE","recommended_client":-1,"latest_client":1.5}""" to Triple(0L, 0L, 0L),
            """{"nonce":"$NONCE","recommended_client":"7","latest_client":null}""" to Triple(0L, 0L, 0L),
            """{"nonce":"$NONCE","recommended_client":[7],"latest_client":true}""" to Triple(0L, 0L, 0L),
        )
        cases.forEach { (body, expected) ->
            val session = MediatorDirectFrame.sessionOf(ackBody(body))!!
            assertEquals(body, expected, Triple(session.minClient, session.recommendedClient, session.latestClient))
        }
    }

    @Test
    fun `should show min_client in the session's text and keep the nonce out`() {
        val text = MediatorDirectFrame.sessionOf(ackBody("""{"nonce":"$NONCE","features":["push/1"],"min_client":57}"""))!!.toString()

        assertTrue(text.contains("minClient=57"))
        assertFalse(text.contains(NONCE))
    }

    // hello

    @Test
    fun `should read the challenge of the mediator's hello`() {
        val hello = """{"type":"https://didcomm.org/navia/1.0/hello","challenge":"nxOV5L-Q5IU1RQVVwZqaVg"}"""

        assertEquals("nxOV5L-Q5IU1RQVVwZqaVg", MediatorDirectFrame.helloChallengeOf(hello))
    }

    @Test
    fun `should take a challenge of 1 to 128 base64url characters and no other`() {
        fun hello(challenge: String) = """{"type":"${MediatorDirectFrame.TYPE_HELLO}","challenge":"$challenge"}"""

        assertEquals("a", MediatorDirectFrame.helloChallengeOf(hello("a")))
        assertEquals("A".repeat(128), MediatorDirectFrame.helloChallengeOf(hello("A".repeat(128))))
        assertNull(MediatorDirectFrame.helloChallengeOf(hello("")))
        assertNull(MediatorDirectFrame.helloChallengeOf(hello("A".repeat(129))))
        assertNull(MediatorDirectFrame.helloChallengeOf(hello("has space")))
        assertNull(MediatorDirectFrame.helloChallengeOf(hello("pad==")))
        assertNull(MediatorDirectFrame.helloChallengeOf(hello("a+b/c")))
    }

    @Test
    fun `should not read a frame that is not a hello as one`() {
        val type = MediatorDirectFrame.TYPE_HELLO
        listOf(
            "not json",
            "[]",
            "{}",
            """{"type":"https://didcomm.org/navia/1.0/auth","challenge":"abc"}""",
            """{"type":"$type"}""",
            """{"type":"$type","challenge":5}""",
            """{"type":"$type","challenge":null}""",
            """{"type":7,"challenge":"abc"}""",
            """{"type":"$type","challenge":"${"A".repeat(2_000)}"}""",
        ).forEach { frame -> assertNull(frame.take(60), MediatorDirectFrame.helloChallengeOf(frame)) }
    }

    // NACK

    @Test
    fun `should read the design's rate_limited NACK with its retry`() {
        val nack = MediatorDirectFrame.nackOf("""{"ids":["req-1"],"code":"rate_limited","retry_after_s":600}""")

        assertEquals(listOf("req-1"), nack.ids)
        assertEquals(NackCode.RATE_LIMITED, nack.code)
        assertEquals(600L, nack.retryAfterSeconds)
    }

    @Test
    fun `should read closed beside gone only, and only when it is true`() {
        listOf(
            """{"ids":["a"],"code":"gone","closed":true}""" to true,
            """{"ids":["a"],"code":"gone"}""" to false,
            """{"ids":["a"],"code":"gone","closed":"true"}""" to false,
            """{"ids":["a"],"code":"forbidden","closed":true}""" to false,
        ).forEach { (body, closed) -> assertEquals(body, closed, MediatorDirectFrame.nackOf(body).closed) }
    }

    @Test
    fun `should map each of the ten codes to itself, update_required included`() {
        NackCode.entries.forEach { code ->
            val nack = MediatorDirectFrame.nackOf("""{"ids":["req-1"],"code":"${code.wire}"}""")
            assertEquals(code, nack.code)
            assertNull(nack.retryAfterSeconds)
        }
    }

    @Test
    fun `should read an unknown, misspelt, missing or non-string code as unavailable`() {
        listOf(
            """{"ids":["req-1"],"code":""}""",
            """{"ids":["req-1"],"code":"teapot"}""",
            """{"ids":["req-1"],"code":"RATE_LIMITED"}""",
            """{"ids":["req-1"],"code":"rate-limited"}""",
            """{"ids":["req-1"]}""",
            """{"ids":["req-1"],"code":7}""",
            """{"ids":["req-1"],"code":null}""",
        ).forEach { raw ->
            assertEquals(raw, NackCode.UNAVAILABLE, MediatorDirectFrame.nackOf(raw).code)
        }
    }

    @Test
    fun `should keep retry_after_s for unavailable, an unknown code read as unavailable included`() {
        assertEquals(30L, MediatorDirectFrame.nackOf("""{"ids":["req-1"],"code":"unavailable","retry_after_s":30}""").retryAfterSeconds)
        assertEquals(30L, MediatorDirectFrame.nackOf("""{"ids":["req-1"],"code":"teapot","retry_after_s":30}""").retryAfterSeconds)
    }

    @Test
    fun `should drop retry_after_s on every code other than rate_limited and unavailable`() {
        NackCode.entries.filterNot { it.mayCarryRetryAfter }.forEach { code ->
            val nack = MediatorDirectFrame.nackOf("""{"ids":["req-1"],"code":"${code.wire}","retry_after_s":30}""")
            assertEquals(code, nack.code)
            assertNull(code.wire, nack.retryAfterSeconds)
        }
    }

    @Test
    fun `should drop a retry_after_s that is not a positive whole number`() {
        // org.json reads 1.5, 600.0, 1e3 and a whole number past the Long range as a Double, and
        // optLong would coerce those and the numeric string to a Long
        listOf("0", "-5", "1.5", "600.0", "1e3", "\"600\"", "null", "true", "99999999999999999999").forEach { raw ->
            val nack = MediatorDirectFrame.nackOf("""{"ids":["req-1"],"code":"rate_limited","retry_after_s":$raw}""")
            assertNull(raw, nack.retryAfterSeconds)
            assertEquals(raw, NackCode.RATE_LIMITED, nack.code)
        }
    }

    @Test
    fun `should keep a retry_after_s beyond the Int range`() {
        val nack = MediatorDirectFrame.nackOf("""{"ids":["req-1"],"code":"unavailable","retry_after_s":4294967296}""")

        assertEquals(4_294_967_296L, nack.retryAfterSeconds)
    }

    @Test
    fun `should read NACK ids by the rule of an ACK's ids`() {
        assertEquals(listOf("a", "b"), MediatorDirectFrame.nackOf("""{"ids":["a","","b"],"code":"invalid"}""").ids)
        assertEquals(emptyList<String>(), MediatorDirectFrame.nackOf("""{"ids":"a","code":"invalid"}""").ids)
        assertEquals(emptyList<String>(), MediatorDirectFrame.nackOf("""{"code":"invalid"}""").ids)
    }

    @Test
    fun `should read a body that is not a JSON object as a NACK naming nothing, unavailable`() {
        listOf("", "not json", "[]").forEach { raw ->
            val nack = MediatorDirectFrame.nackOf(raw)
            assertEquals(raw, emptyList<String>(), nack.ids)
            assertEquals(raw, NackCode.UNAVAILABLE, nack.code)
            assertNull(raw, nack.retryAfterSeconds)
        }
    }

    // content reply

    @Test
    fun `should read request_id when it is a non-blank string`() {
        assertEquals("req-1", MediatorDirectFrame.requestIdOf("""{"request_id":"req-1","url":"https://example.org/blob"}"""))
    }

    @Test
    fun `should report no request_id when it is missing, blank or not a string`() {
        listOf(
            """{"url":"x"}""",
            """{"request_id":""}""",
            """{"request_id":"  "}""",
            """{"request_id":7}""",
            """{"request_id":null}""",
            """{"request_id":["req-1"]}""",
            "not json",
            "",
        ).forEach { raw ->
            assertNull(raw, MediatorDirectFrame.requestIdOf(raw))
        }
    }

    @Test
    fun `should keep a reply's body out of the result's text`() {
        val body = """{"request_id":"req-1","token":"secret-grant-token"}"""

        val text = ControlResult.Replied(type = "https://didcomm.org/navia/1.0/blob-upload-grant", body = body).toString()

        assertFalse(text.contains("secret-grant-token"))
        assertFalse(text.contains("req-1"))
    }
}
