package com.nyx.nyxchat.domain.control

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class PinCodecTest {

    private fun body(pin: Any? = true, until: Any? = 0, at: Any? = 5, id: Any? = "msg-1", from: Any? = "did:key:zPeer") = JSONObject().apply {
        put("id", id)
        put("from", from)
        if (pin != null) put("pin", pin)
        if (until != null) put("until", until)
        if (at != null) put("at", at)
    }

    @Test
    fun `should round trip a pin and an unpin, and drop what breaks the rules`() {
        val sent = JSONObject(PinCodec.frameOf("msg-1", "did:key:zPeer", true, 1_800_000L, 7, "did:key:zOur", "did:key:zPeer")).getJSONObject("body")
        val pinned = PinCodec.parse(sent)!!
        assertEquals(listOf("msg-1", "did:key:zPeer", true, 1_800_000L, 7L), listOf(pinned.targetId, pinned.targetSender, pinned.pin, pinned.until, pinned.at))

        val unsent = JSONObject(PinCodec.frameOf("msg-1", "did:key:zPeer", false, 0, 8, "did:key:zOur", "did:key:zPeer")).getJSONObject("body")
        assertFalse("an unpin carries no until", unsent.has("until"))
        assertFalse(PinCodec.parse(unsent)!!.pin)

        // An unpin ignores an until it carries, and a field the frame does not define changes nothing
        assertEquals(0L, PinCodec.parse(body(pin = false, until = 99).put("extra", 1))!!.until)

        val malformed = mapOf(
            "no body" to null,
            "id breaks the rule" to body(id = ""),
            "id not a string" to body(id = 3),
            "from blank" to body(from = " "),
            "from over 2048 bytes" to body(from = "d".repeat(2_049)),
            "at zero" to body(at = 0),
            "at negative" to body(at = -1),
            "at a string" to body(at = "5"),
            "at a fraction" to body(at = 5.5),
            "at missing" to body(at = null),
            "pin missing" to body(pin = null),
            "pin a string" to body(pin = "true"),
            "pin without until" to body(until = null),
            "until negative" to body(until = -1),
            "until a string" to body(until = "0"),
        )
        malformed.forEach { (case, input) -> assertNull(case, PinCodec.parse(input)) }
    }

    @Test
    fun `should leave a pin whose end has passed not pinned`() {
        val now = 1_000L
        assertTrue(PinFrame("m", "d", true, 0, 1).pinsAt(now))
        assertTrue(PinFrame("m", "d", true, 1_001, 1).pinsAt(now))
        assertFalse(PinFrame("m", "d", true, 1_000, 1).pinsAt(now))
        assertFalse(PinFrame("m", "d", true, 999, 1).pinsAt(now))
        assertFalse(PinFrame("m", "d", false, 0, 1).pinsAt(now))
    }
}
