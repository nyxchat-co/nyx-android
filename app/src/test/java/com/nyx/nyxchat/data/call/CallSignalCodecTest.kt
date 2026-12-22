package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.RenegotiationReason
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [CallSignalCodec] against the messages and limits of `docs/protocols/calls.md`, "The call protocol `navia-call/1.0`".
 *
 * Runs under Robolectric for Android's `org.json`, the parser the call decode path hands the body
 * over in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallSignalCodecTest {

    private val codec = CallSignalCodec()

    private val callId = requireNotNull(CallId.parse(CALL_ID))
    private val sdp = "v=0\r\no=- 4611731400430051336 2 IN IP4 127.0.0.1\r\na=ice-ufrag:Xy7q\r\na=candidate:1 1 udp 41885439 104.30.0.1 61234 typ relay raddr 0.0.0.0 rport 0\r\n"
    private val candidate = IceCandidate("candidate:1 1 udp 41885439 104.30.0.1 61234 typ relay raddr 0.0.0.0 rport 0 generation 0 ufrag Xy7q", "0", 0)

    // round trips

    @Test
    fun `should round-trip every message type`() {
        val signals = listOf(
            CallSignal.Offer(callId, 1, CallMedia.VIDEO, sdp),
            CallSignal.Offer(callId, 1, CallMedia.AUDIO, sdp),
            CallSignal.Answer(callId, 1, 1, CallMedia.AUDIO, sdp),
            CallSignal.Ice(callId, 2, "Xy7q", listOf(candidate, candidate.copy(sdpMid = "1", sdpMLineIndex = 1)), complete = false),
            CallSignal.Ice(callId, 3, "Xy7q", emptyList(), complete = true),
            CallSignal.Renegotiate(callId, 7, 2, RenegotiationReason.ICE_RESTART, CallMedia.AUDIO, sdp),
            CallSignal.Renegotiate(callId, 8, 3, RenegotiationReason.MEDIA, CallMedia.VIDEO, sdp),
            CallSignal.ScreenShare(callId, 5, sharing = true),
            CallSignal.ScreenShare(callId, 6, sharing = false),
            CallSignal.Ringing(callId, 4),
        ) + CallEndReason.entries.map { CallSignal.End(callId, 9, it) }

        for (signal in signals) {
            val encoded = codec.encode(signal) as CallSignalEncodeResult.Encoded
            val wire = encoded.body.toString()
            val parsed = codec.parse(encoded.type, JSONObject(wire), wire.toByteArray().size)

            assertEquals(signal.toString(), CallSignalParseResult.Valid(signal), parsed)
            assertEquals("the body, with its call id and description, stays out of toString", "Encoded(type=${encoded.type})", encoded.toString())
        }
    }

    @Test
    fun `should write the members and types of the examples in §4 2`() {
        val offer = codec.encode(CallSignal.Offer(callId, 1, CallMedia.VIDEO, sdp)) as CallSignalEncodeResult.Encoded
        val end = codec.encode(CallSignal.End(callId, 9, CallEndReason.HANGUP)) as CallSignalEncodeResult.Encoded
        val ice = codec.encode(CallSignal.Ice(callId, 2, "Xy7q", listOf(candidate), complete = false)) as CallSignalEncodeResult.Encoded

        assertEquals("https://didcomm.org/navia-call/1.0/offer", offer.type)
        assertEquals(setOf("call_id", "seq", "rev", "media", "sdp"), offer.body.keys().asSequence().toSet())
        assertEquals(1L, offer.body.getLong("rev"))
        assertEquals(JSONArray(listOf("audio", "video")).toString(), offer.body.getJSONArray("media").toString())
        assertEquals("https://didcomm.org/navia-call/1.0/end", end.type)
        assertEquals("hangup", end.body.getString("reason"))
        val wireCandidate = ice.body.getJSONArray("candidates").getJSONObject(0)
        assertEquals(setOf("candidate", "sdp_mid", "sdp_m_line_index"), wireCandidate.keys().asSequence().toSet())
        assertFalse(ice.body.getBoolean("complete"))
    }

    @Test
    fun `should know the call protocol by its namespace`() {
        assertTrue(CallSignalCodec.isCallType("https://didcomm.org/navia-call/1.0/offer"))
        assertTrue(CallSignalCodec.isCallType("https://didcomm.org/navia-call/1.0/whatever-comes-next"))
        assertFalse(CallSignalCodec.isCallType("https://didcomm.org/navia/1.0/call-relay"))
        assertFalse(CallSignalCodec.isCallType("https://didcomm.org/navia-whistle/1.0/message"))
    }

    // receiver rules

    @Test
    fun `should reject an unknown type and a type outside the call protocol`() {
        assertInvalid(CallSignalRejection.TYPE, offerBody(), type = "https://didcomm.org/navia-call/1.0/hold")
        assertInvalid(CallSignalRejection.TYPE, offerBody(), type = "https://didcomm.org/navia/1.0/ack")
    }

    @Test
    fun `should hold the body under 48 KiB as it came off the wire`() {
        assertValid(offerBody(), bodyBytes = CallConstants.MAX_INNER_MESSAGE_BYTES - 1)
        assertInvalid(CallSignalRejection.BODY_TOO_LARGE, offerBody(), bodyBytes = CallConstants.MAX_INNER_MESSAGE_BYTES)
        assertInvalid(CallSignalRejection.BODY_TOO_LARGE, offerBody(), bodyBytes = -1)
    }

    @Test
    fun `should reject a call id that is not a lowercase UUID v4`() {
        for (value in listOf("6F1C2A7E-3B9D-4C51-9A0E-1D2F3B4C5D6E", "6f1c2a7e-3b9d-1c51-9a0e-1d2f3b4c5d6e", "", 42, JSONObject.NULL)) {
            assertInvalid(CallSignalRejection.CALL_ID, offerBody().put("call_id", value))
        }
        assertInvalid(CallSignalRejection.CALL_ID, offerBody().apply { remove("call_id") })
    }

    @Test
    fun `should reject a seq that is not an integer from 1`() {
        for (value in listOf(0, -1, 1.0, 1.5, "1", true)) {
            assertInvalid(CallSignalRejection.SEQ, offerBody().put("seq", value))
        }
        assertValid(offerBody().put("seq", Long.MAX_VALUE))
    }

    @Test
    fun `should require rev 1 on an offer and a rev from 1 elsewhere`() {
        assertInvalid(CallSignalRejection.REV, offerBody().put("rev", 2))
        assertInvalid(CallSignalRejection.REV, offerBody().apply { remove("rev") })
        assertInvalid(CallSignalRejection.REV, answerBody().put("rev", 0), type = TYPE_ANSWER)
        assertInvalid(CallSignalRejection.REV, answerBody().put("rev", 2.0), type = TYPE_ANSWER)
        assertValid(answerBody().put("rev", 5), type = TYPE_ANSWER)
    }

    @Test
    fun `should require audio in media, read video, and ignore other entries`() {
        assertInvalid(CallSignalRejection.MEDIA, offerBody().put("media", JSONArray(listOf("video"))))
        assertInvalid(CallSignalRejection.MEDIA, offerBody().put("media", JSONArray()))
        assertInvalid(CallSignalRejection.MEDIA, offerBody().put("media", "audio"))
        assertInvalid(CallSignalRejection.MEDIA, offerBody().put("media", JSONArray(listOf("audio", 1))))
        assertInvalid(CallSignalRejection.MEDIA, offerBody().put("media", JSONArray(List(9) { "audio" })))

        val missing = assertValid(offerBody().apply { remove("media") }) as CallSignal.Offer
        assertEquals(CallMedia.AUDIO, missing.media)
        val withScreen = assertValid(offerBody().put("media", JSONArray(listOf("audio", "screen")))) as CallSignal.Offer
        val withVideo = assertValid(offerBody().put("media", JSONArray(listOf("video", "audio")))) as CallSignal.Offer
        assertEquals(CallMedia.AUDIO, withScreen.media)
        assertEquals(CallMedia.VIDEO, withVideo.media)
    }

    @Test
    fun `should hold sdp to 1 to 32 768 characters`() {
        assertValid(offerBody().put("sdp", "v".repeat(CallConstants.MAX_SDP_CHARS)))
        assertInvalid(CallSignalRejection.SDP, offerBody().put("sdp", "v".repeat(CallConstants.MAX_SDP_CHARS + 1)))
        assertInvalid(CallSignalRejection.SDP, offerBody().put("sdp", ""))
        assertInvalid(CallSignalRejection.SDP, offerBody().put("sdp", JSONObject.NULL))
        assertInvalid(CallSignalRejection.SDP, offerBody().put("sdp", 7))
    }

    @Test
    fun `should hold an ice batch to at most 16 candidates of at most 512 characters`() {
        assertValid(iceBody(List(16) { candidateObject() }), type = TYPE_ICE)
        assertInvalid(CallSignalRejection.CANDIDATES, iceBody(List(17) { candidateObject() }), type = TYPE_ICE)
        assertValid(iceBody(listOf(candidateObject("c".repeat(CallConstants.MAX_CANDIDATE_CHARS)))), type = TYPE_ICE)
        assertInvalid(CallSignalRejection.CANDIDATE, iceBody(listOf(candidateObject("c".repeat(CallConstants.MAX_CANDIDATE_CHARS + 1)))), type = TYPE_ICE)
    }

    @Test
    fun `should accept a candidate without sdp_mid and send none for a null one`() {
        val parsed = assertValid(iceBody(listOf(candidateObject().apply { remove("sdp_mid") })), type = TYPE_ICE) as CallSignal.Ice
        assertEquals(null, parsed.candidates.single().sdpMid)

        val encoded = codec.encode(CallSignal.Ice(callId, 2, "Xy7q", listOf(candidate.copy(sdpMid = null)), complete = false)) as CallSignalEncodeResult.Encoded
        val wire = encoded.body.getJSONArray("candidates").getJSONObject(0)
        assertEquals(setOf("candidate", "sdp_m_line_index"), wire.keys().asSequence().toSet())
    }

    @Test
    fun `should reject a malformed candidate`() {
        val malformed = listOf(
            candidateObject(""),
            candidateObject().apply { remove("candidate") },
            candidateObject().put("sdp_mid", ""),
            candidateObject().put("sdp_mid", 0),
            candidateObject().put("sdp_mid", "m".repeat(33)),
            candidateObject().put("sdp_m_line_index", -1),
            candidateObject().put("sdp_m_line_index", 64),
            candidateObject().put("sdp_m_line_index", "0"),
        )
        for (entry in malformed) assertInvalid(CallSignalRejection.CANDIDATE, iceBody(listOf(entry)), type = TYPE_ICE)
        assertInvalid(CallSignalRejection.CANDIDATE, iceBody(listOf("candidate:1")), type = TYPE_ICE)
    }

    @Test
    fun `should require a ufrag of 4 to 256 ice-chars`() {
        for (ufrag in listOf("abc", "a".repeat(257), "ab cd", "ab-cd", "")) {
            assertInvalid(CallSignalRejection.UFRAG, iceBody(listOf(candidateObject())).put("ufrag", ufrag), type = TYPE_ICE)
        }
        assertValid(iceBody(listOf(candidateObject())).put("ufrag", "a+/9"), type = TYPE_ICE)
    }

    @Test
    fun `should read an absent complete as false, need it for an empty batch, and reject a non-boolean`() {
        val absent = assertValid(iceBody(listOf(candidateObject())).apply { remove("complete") }, type = TYPE_ICE) as CallSignal.Ice
        assertFalse(absent.complete)
        val asNull = assertValid(iceBody(listOf(candidateObject())).put("complete", JSONObject.NULL), type = TYPE_ICE) as CallSignal.Ice
        assertFalse(asNull.complete)
        assertInvalid(CallSignalRejection.CANDIDATES, iceBody(emptyList()).put("complete", false), type = TYPE_ICE)
        assertValid(iceBody(emptyList()).put("complete", true), type = TYPE_ICE)
        assertInvalid(CallSignalRejection.COMPLETE, iceBody(listOf(candidateObject())).put("complete", "true"), type = TYPE_ICE)
        assertInvalid(CallSignalRejection.CANDIDATES, iceBody(listOf(candidateObject())).put("candidates", "x"), type = TYPE_ICE)
    }

    @Test
    fun `should read an unknown end reason as failed, a missing one as hangup, and reject one of another type`() {
        val unknown = assertValid(endBody().put("reason", "teleported"), type = TYPE_END) as CallSignal.End
        assertEquals(CallEndReason.FAILED, unknown.reason)
        val missing = assertValid(endBody().apply { remove("reason") }, type = TYPE_END) as CallSignal.End
        assertEquals(CallEndReason.HANGUP, missing.reason)
        assertInvalid(CallSignalRejection.REASON, endBody().put("reason", 3), type = TYPE_END)
    }

    @Test
    fun `should read an unknown renegotiate reason as an ICE restart`() {
        val unknown = assertValid(renegotiateBody().put("reason", "codec"), type = TYPE_RENEGOTIATE) as CallSignal.Renegotiate
        assertEquals(RenegotiationReason.ICE_RESTART, unknown.reason)
        assertInvalid(CallSignalRejection.REASON, renegotiateBody().apply { remove("reason") }, type = TYPE_RENEGOTIATE)
    }

    @Test
    fun `should put a screen share on the wire as a call id, a seq and a boolean`() {
        val encoded = codec.encode(CallSignal.ScreenShare(callId, 5, sharing = true)) as CallSignalEncodeResult.Encoded

        assertEquals("https://didcomm.org/navia-call/1.0/screen_share", encoded.type)
        assertEquals(JSONObject().put("call_id", CALL_ID).put("seq", 5).put("sharing", true).toString(), encoded.body.toString())
    }

    @Test
    fun `should reject a screen share whose sharing is missing or not a boolean`() {
        assertInvalid(CallSignalRejection.SHARING, screenBody().apply { remove("sharing") }, type = TYPE_SCREEN_SHARE)
        assertInvalid(CallSignalRejection.SHARING, screenBody().put("sharing", "true"), type = TYPE_SCREEN_SHARE)
        assertInvalid(CallSignalRejection.SHARING, screenBody().put("sharing", 1), type = TYPE_SCREEN_SHARE)
        assertInvalid(CallSignalRejection.SEQ, screenBody().put("seq", 0), type = TYPE_SCREEN_SHARE)
    }

    @Test
    fun `should ignore unknown members, including a sender clock`() {
        val parsed = assertValid(offerBody().put("sent_at", 1_700_000_000).put("future", JSONObject().put("x", 1)))

        assertEquals(CallSignal.Offer(callId, 1, CallMedia.AUDIO, sdp), parsed)
    }

    // sender rules

    @Test
    fun `should refuse to encode what a receiver would drop`() {
        assertEquals(
            CallSignalEncodeResult.Invalid(CallSignalRejection.SDP),
            codec.encode(CallSignal.Offer(callId, 1, CallMedia.AUDIO, "v".repeat(CallConstants.MAX_SDP_CHARS + 1))),
        )
        assertEquals(CallSignalEncodeResult.Invalid(CallSignalRejection.SEQ), codec.encode(CallSignal.Ringing(callId, 0)))
        assertEquals(
            CallSignalEncodeResult.Invalid(CallSignalRejection.CANDIDATES),
            codec.encode(CallSignal.Ice(callId, 2, "Xy7q", emptyList(), complete = false)),
        )
        assertEquals(
            CallSignalEncodeResult.Invalid(CallSignalRejection.CANDIDATE),
            codec.encode(CallSignal.Ice(callId, 2, "Xy7q", listOf(candidate.copy(sdpMid = "")), complete = false)),
        )
    }

    @Test
    fun `should keep the encoded body inside the sender's budget`() {
        // 32 768 characters that each escape to six bytes in compact JSON
        val escaped = "\u0001".repeat(CallConstants.MAX_SDP_CHARS)

        assertEquals(CallSignalEncodeResult.Invalid(CallSignalRejection.BODY_TOO_LARGE), codec.encode(CallSignal.Offer(callId, 1, CallMedia.AUDIO, escaped)))
        assertTrue(codec.encode(CallSignal.Offer(callId, 1, CallMedia.AUDIO, "v".repeat(CallConstants.MAX_SDP_CHARS))) is CallSignalEncodeResult.Encoded)
        assertEquals(44_544, CallSignalCodec.SENDER_MAX_BODY_BYTES)
    }

    private fun assertValid(body: JSONObject, type: String = TYPE_OFFER, bodyBytes: Int = body.toString().toByteArray().size): CallSignal {
        val result = codec.parse(type, body, bodyBytes)
        assertTrue("expected valid, got $result", result is CallSignalParseResult.Valid)
        return (result as CallSignalParseResult.Valid).signal
    }

    private fun assertInvalid(reason: CallSignalRejection, body: JSONObject, type: String = TYPE_OFFER, bodyBytes: Int = 1_000) {
        assertEquals(body.toString(), CallSignalParseResult.Invalid(reason), codec.parse(type, body, bodyBytes))
    }

    private fun offerBody(): JSONObject = JSONObject()
        .put("call_id", CALL_ID)
        .put("seq", 1)
        .put("rev", 1)
        .put("media", JSONArray(listOf("audio")))
        .put("sdp", sdp)

    private fun answerBody(): JSONObject = offerBody()

    private fun renegotiateBody(): JSONObject = offerBody().put("rev", 2).put("reason", "media")

    private fun screenBody(): JSONObject = JSONObject().put("call_id", CALL_ID).put("seq", 5).put("sharing", true)

    private fun endBody(): JSONObject = JSONObject().put("call_id", CALL_ID).put("seq", 9).put("reason", "hangup")

    private fun iceBody(candidates: List<Any>): JSONObject = JSONObject()
        .put("call_id", CALL_ID)
        .put("seq", 2)
        .put("ufrag", "Xy7q")
        .put("candidates", JSONArray(candidates))
        .put("complete", false)

    private fun candidateObject(line: String = candidate.candidate): JSONObject = JSONObject()
        .put("candidate", line)
        .put("sdp_mid", "0")
        .put("sdp_m_line_index", 0)

    private companion object {
        const val CALL_ID = "6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"
        const val TYPE_OFFER = CallSignalCodec.TYPE_OFFER
        const val TYPE_ANSWER = CallSignalCodec.TYPE_ANSWER
        const val TYPE_ICE = CallSignalCodec.TYPE_ICE
        const val TYPE_RENEGOTIATE = CallSignalCodec.TYPE_RENEGOTIATE
        const val TYPE_END = CallSignalCodec.TYPE_END
        const val TYPE_SCREEN_SHARE = CallSignalCodec.TYPE_SCREEN_SHARE
    }
}
