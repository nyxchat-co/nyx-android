package com.nyx.nyxchat.data.websocket

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [MediatorEnvelope] — the wire contract between the client and the mediator.
 *
 * The load-bearing decision here is which id goes into our ACK's `body.ids`. The mediator keys its
 * delivery window on the `delivery_id` it issues; ACKing the inner DIDComm message id instead
 * matches nothing server-side, and the window stalls once ten deliveries go unacknowledged.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MediatorEnvelopeTest {

    private val jwe = JSONObject().apply {
        put("protected", "eyJ0eXAiOiJhcHBsaWNhdGlvbi9kaWRjb21tLWVuY3J5cHRlZCtqc29uIn0")
        put("iv", "iv-value")
        put("ciphertext", "ciphertext-value")
        put("tag", "tag-value")
    }

    // ACK target choice

    @Test
    fun `should ACK the delivery id, else the inner message id, and nothing when neither is usable`() {
        val rows = listOf(
            "delivery-uuid" to MediatorEnvelope.ackTargetFor(deliveryId = "delivery-uuid", innerMessageId = "inner-msg-id"),
            "inner-msg-id" to MediatorEnvelope.ackTargetFor(deliveryId = null, innerMessageId = "inner-msg-id"),
            "inner-msg-id" to MediatorEnvelope.ackTargetFor(deliveryId = "   ", innerMessageId = "inner-msg-id"),
            "delivery-uuid" to MediatorEnvelope.ackTargetFor(deliveryId = "delivery-uuid"),
            null to MediatorEnvelope.ackTargetFor(deliveryId = null),
            null to MediatorEnvelope.ackTargetFor(deliveryId = "   "),
        )

        rows.forEachIndexed { i, (expected, actual) -> assertEquals("row $i", expected, actual) }
    }

    @Test
    fun `should read received_at from a delivery frame`() {
        val frame = JSONObject().apply {
            put("delivery_id", "delivery-1")
            put("received_at", 1_700_000_000_000L)
            put("json", jwe)
        }.toString()

        assertEquals(1_700_000_000_000L, MediatorEnvelope.parse(frame).receivedAt)
    }

    @Test
    fun `should have no received_at on an older mediator's frame`() {
        val frame = JSONObject().apply {
            put("delivery_id", "delivery-1")
            put("json", jwe)
        }.toString()

        assertNull(MediatorEnvelope.parse(frame).receivedAt)
    }

    @Test
    fun `should read a garbage received_at as none`() {
        listOf("\"yesterday\"", "1700000000000.5", "1.7e12", "-5", "0", "true", "null", "9999999999999999", "{}", "[1]").forEach { value ->
            val frame = """{"delivery_id":"delivery-1","received_at":$value,"json":"eyJhbGciOiJkaXIifQ"}"""
            assertNull("received_at $value", MediatorEnvelope.parse(frame).receivedAt)
        }
    }

    @Test
    fun `should take no received_at from a frame that has no json member`() {
        // Without a json member the frame is itself the payload, which the sender wrote: only the
        // wrapper the mediator builds (build_delivery_frame) carries the mediator's own time
        val bareWithId = """{"delivery_id":"delivery-1","received_at":1700000000000,"protected":"p"}"""
        val bare = """{"received_at":1700000000000,"protected":"p","ciphertext":"c"}"""

        assertNull(MediatorEnvelope.parse(bareWithId).receivedAt)
        assertNull(MediatorEnvelope.parse(bare).receivedAt)
    }

    @Test
    fun `should read received_at from the wrapper and not from the json member's own`() {
        val inner = """{"received_at":1700000000111,"ciphertext":"c"}"""
        val frame = """{"delivery_id":"delivery-1","received_at":1700000000000,"json":$inner}"""
        val noTime = """{"delivery_id":"delivery-1","json":$inner}"""

        assertEquals(1_700_000_000_000L, MediatorEnvelope.parse(frame).receivedAt)
        assertNull(MediatorEnvelope.parse(noTime).receivedAt)
    }

    @Test
    fun `should keep the redelivery key of a delivery whatever received_at says`() {
        val first = """{"delivery_id":"delivery-1","received_at":1700000000000,"json":"eyJhbGciOiJkaXIifQ"}"""
        val second = """{"delivery_id":"delivery-2","received_at":1700000999000,"json":"eyJhbGciOiJkaXIifQ"}"""

        assertEquals(MediatorEnvelope.parse(first).redeliveryKey, MediatorEnvelope.parse(second).redeliveryKey)
    }

    // inbound frame parsing

    @Test
    fun `should read delivery id and unwrap json when the mediator sends both`() {
        // Given - the shape a delivery-id-aware mediator sends
        val frame = JSONObject().apply {
            put("delivery_id", "8f14e45f-ea11-4b1c-a1e1-2b1a3c4d5e6f")
            put("json", jwe)
        }.toString()

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then
        assertEquals("8f14e45f-ea11-4b1c-a1e1-2b1a3c4d5e6f", parsed.deliveryId)
        assertEquals("ciphertext-value", JSONObject(parsed.payload).getString("ciphertext"))
    }

    @Test
    fun `should unwrap json with a null delivery id on an older mediator`() {
        // Given - today's shape, before the server change
        val frame = JSONObject().put("json", jwe).toString()

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then
        assertNull("An older mediator sends no delivery id", parsed.deliveryId)
        assertEquals("ciphertext-value", JSONObject(parsed.payload).getString("ciphertext"))
    }

    @Test
    fun `should pass a bare JWE frame through untouched`() {
        // Given - server-generated frames (such as the ACK for our own messages) are bare JWEs
        val frame = jwe.toString()

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then
        assertNull(parsed.deliveryId)
        assertEquals("ciphertext-value", JSONObject(parsed.payload).getString("ciphertext"))
    }

    @Test
    fun `should pass a non-JSON frame through untouched`() {
        // Given - the mediator answers a rejected handshake with plain text
        val frame = "Authentication failed: message is not a valid JWE"

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then
        assertNull(parsed.deliveryId)
        assertEquals(frame, parsed.payload)
    }

    @Test
    fun `should handle a json member that is a string rather than an object`() {
        // Given - base64 attachments arrive as a string in the same slot
        val frame = JSONObject().apply {
            put("delivery_id", "delivery-uuid")
            put("json", "eyJhbGciOiJkaXIifQ")
        }.toString()

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then
        assertEquals("delivery-uuid", parsed.deliveryId)
        assertEquals("eyJhbGciOiJkaXIifQ", parsed.payload)
    }

    // redelivery key

    @Test
    fun `should key two deliveries of one stored JSON message the same`() {
        // Given - the mediator inserts a fresh delivery id beside the stored `json` object each time
        val first = "{\"json\":$jwe,\"delivery_id\":\"8f14e45f-0000-4000-8000-000000000001\"}"
        val second = "{\"json\":$jwe,\"delivery_id\":\"8f14e45f-0000-4000-8000-000000000002\"}"

        // When
        val one = MediatorEnvelope.parse(first)
        val two = MediatorEnvelope.parse(second)

        // Then - two deliveries, one key, and the key is the payload that gets unpacked
        assertNotEquals(one.deliveryId, two.deliveryId)
        assertEquals(one.redeliveryKey, two.redeliveryKey)
        assertEquals(one.payload, one.redeliveryKey)
        assertEquals("ciphertext-value", JSONObject(one.payload).getString("ciphertext"))
    }

    @Test
    fun `should key two deliveries of one stored non-object message the same`() {
        // Given - a stored payload that is not an object arrives wrapped, delivery id first
        val first = "{\"delivery_id\":\"delivery-1\",\"json\":\"eyJhbGciOiJkaXIifQ\"}"
        val second = "{\"delivery_id\":\"delivery-2\",\"json\":\"eyJhbGciOiJkaXIifQ\"}"

        // When
        val one = MediatorEnvelope.parse(first)
        val two = MediatorEnvelope.parse(second)

        // Then
        assertEquals("delivery-1", one.deliveryId)
        assertEquals("delivery-2", two.deliveryId)
        assertEquals("eyJhbGciOiJkaXIifQ", one.redeliveryKey)
        assertEquals(one.redeliveryKey, two.redeliveryKey)
        assertEquals("eyJhbGciOiJkaXIifQ", one.payload)
    }

    @Test
    fun `should leave the delivery id out of the key of an object frame with no json member`() {
        // Given - a bare JWE object that carries the delivery id among its own members
        val first = JSONObject(jwe.toString()).put("delivery_id", "delivery-1").toString()
        val second = JSONObject(jwe.toString()).put("delivery_id", "delivery-2").toString()

        // When
        val one = MediatorEnvelope.parse(first)
        val two = MediatorEnvelope.parse(second)

        // Then - one key for both, the object without its delivery id
        assertEquals("delivery-1", one.deliveryId)
        assertEquals(one.redeliveryKey, two.redeliveryKey)
        assertEquals(jwe.toString(), one.redeliveryKey)
        assertFalse(JSONObject(one.redeliveryKey).has("delivery_id"))

        // And - the payload is still the frame exactly as it arrived
        assertEquals(first, one.payload)
        assertEquals(second, two.payload)
    }

    @Test
    fun `should key a non-JSON frame on the frame itself`() {
        val frame = "eyJhbGciOiJFQ0RILUVTIn0.not-an-object"

        val parsed = MediatorEnvelope.parse(frame)

        assertEquals(frame, parsed.redeliveryKey)
        assertEquals(frame, parsed.payload)
    }

    @Test
    fun `should key a frame on its text without the delivery id when org json cannot write it back`() {
        // Given - Android's lenient reader takes a bare NaN as an array element (JSONArray.put(Object)
        // skips the finite-number check an object member gets), and the writer refuses it, so the
        // object with its delivery id removed serialises to null
        val frame = "{\"delivery_id\":\"d-1\",\"x\":[NaN]}"

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then - the frame was read as an object, and its text without the delivery id keys it
        assertEquals("d-1", parsed.deliveryId)
        assertEquals("{\"x\":[NaN]}", parsed.redeliveryKey)
        assertEquals(frame, parsed.payload)
    }

    @Test
    fun `should pass the frame on whole when the json member cannot be written back`() {
        // Given - a json member Android's reader accepts and its writer refuses, so the member's
        // text comes back null; the mediator cannot send this shape, it serialises a serde_json value
        val frame = "{\"delivery_id\":\"d-1\",\"json\":{\"x\":[NaN]}}"

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then - the delivery id is read, and the frame itself is what gets unpacked and keyed
        assertEquals("d-1", parsed.deliveryId)
        assertEquals(frame, parsed.payload)
        assertEquals(frame, parsed.redeliveryKey)
    }

    @Test
    fun `should keep one key across deliveries when the object cannot be written back`() {
        // Given - the same stored object, which org.json reads but cannot print, under two ids
        val first = "{\"protected\":\"eyJ\",\"x\":[1e999],\"delivery_id\":\"d-1\"}"
        val second = "{\"protected\":\"eyJ\",\"x\":[1e999],\"delivery_id\":\"d-2\"}"
        val leading = "{\"delivery_id\":\"d-3\",\"protected\":\"eyJ\",\"x\":[1e999]}"

        // When
        val one = MediatorEnvelope.parse(first)
        val two = MediatorEnvelope.parse(second)
        val three = MediatorEnvelope.parse(leading)

        // Then - the delivery ids differ, the key does not, and the id is out of the key
        assertEquals("d-1", one.deliveryId)
        assertEquals("d-2", two.deliveryId)
        assertEquals(one.redeliveryKey, two.redeliveryKey)
        assertEquals(one.redeliveryKey, three.redeliveryKey)
        assertEquals("{\"protected\":\"eyJ\",\"x\":[1e999]}", one.redeliveryKey)
        assertEquals(first, one.payload)
    }

    // frames org.json cannot read

    /** Fails the test unless org.json refuses [frame], so each case below runs the text scan. */
    private fun assertUnreadable(frame: String) {
        assertThrows(JSONException::class.java) { JSONObject(frame) }
    }

    @Test
    fun `should recover the delivery id of a queued object org json cannot read`() {
        // Given - a stored JWE-shaped object with a top-level 1e999 member, which the mediator's
        // arbitrary_precision serde_json relays and build_delivery_frame gives a delivery id; an
        // object member that large is a number org.json refuses to hold
        val first = """{"protected":"eyJ","ciphertext":"c","x":1e999,"delivery_id":"d-1"}"""
        val second = """{"protected":"eyJ","ciphertext":"c","x":1e999,"delivery_id":"d-2"}"""
        assertUnreadable(first)

        // When
        val one = MediatorEnvelope.parse(first)
        val two = MediatorEnvelope.parse(second)

        // Then - the mediator's delivery id is recovered, the frame goes to Navia whole, and the
        // key leaves the id out so both deliveries share it
        assertEquals("d-1", one.deliveryId)
        assertEquals("d-2", two.deliveryId)
        assertEquals(first, one.payload)
        assertEquals("""{"protected":"eyJ","ciphertext":"c","x":1e999}""", one.redeliveryKey)
        assertEquals(one.redeliveryKey, two.redeliveryKey)
    }

    @Test
    fun `should recover the delivery id when it leads the frame or sits among whitespace`() {
        // Given - the member first, and the same member with whitespace around its colon
        val leading = """{"delivery_id":"d-1","x":-1e+999}"""
        val spaced = "{ \"x\" : 1e999 ,\n  \"delivery_id\"\t:  \"d-2\" }"
        assertUnreadable(leading)
        assertUnreadable(spaced)

        // Then
        assertEquals("d-1", MediatorEnvelope.parse(leading).deliveryId)
        assertEquals("""{"x":-1e+999}""", MediatorEnvelope.parse(leading).redeliveryKey)
        assertEquals("d-2", MediatorEnvelope.parse(spaced).deliveryId)
    }

    @Test
    fun `should not take a delivery id from a nested object or array`() {
        // Given - the key appears only below the top level
        val inObject = """{"x":1e999,"inner":{"delivery_id":"d-nested"}}"""
        val inArray = """{"x":1e999,"list":[{"delivery_id":"d-listed"}],"more":[["delivery_id"]]}"""
        assertUnreadable(inObject)
        assertUnreadable(inArray)

        // When
        val objectParsed = MediatorEnvelope.parse(inObject)
        val arrayParsed = MediatorEnvelope.parse(inArray)

        // Then - no delivery id, and the frame is its own payload and key, as before
        assertNull(objectParsed.deliveryId)
        assertEquals(inObject, objectParsed.payload)
        assertEquals(inObject, objectParsed.redeliveryKey)
        assertNull(arrayParsed.deliveryId)
        assertEquals(inArray, arrayParsed.redeliveryKey)
    }

    @Test
    fun `should not take a delivery id from inside a string value`() {
        // Given - the member spelled out inside a string, and a value that is the bare key text
        val quoted = """{"x":1e999,"note":"\"delivery_id\":\"d-quoted\""}"""
        val keyAsValue = """{"k":"delivery_id","x":1e999}"""
        assertUnreadable(quoted)
        assertUnreadable(keyAsValue)

        // Then
        assertNull(MediatorEnvelope.parse(quoted).deliveryId)
        assertEquals(quoted, MediatorEnvelope.parse(quoted).redeliveryKey)
        assertNull(MediatorEnvelope.parse(keyAsValue).deliveryId)
    }

    @Test
    fun `should recover the delivery id behind escaped quotes and braces in earlier strings`() {
        // Given - strings before the real member hold escaped quotes, a backslash before a quote,
        // braces, brackets and a quoted copy of the member
        val frame = """{"note":"a \"}\" { [ \\\" \"delivery_id\":\"d-fake\"","x":1e999,"delivery_id":"d-real"}"""
        assertUnreadable(frame)

        // When
        val parsed = MediatorEnvelope.parse(frame)

        // Then
        assertEquals("d-real", parsed.deliveryId)
        assertEquals(frame, parsed.payload)
        assertFalse(parsed.redeliveryKey.contains("d-real"))
    }

    @Test
    fun `should not match an escaped spelling of the key, a repeated key or a value that is not a string`() {
        val escaped = """{"delivery\u005fid":"d-1","x":1e999}"""
        val repeated = """{"delivery_id":"d-1","x":1e999,"delivery_id":"d-2"}"""
        val numeric = """{"delivery_id":42,"x":1e999}"""
        listOf(escaped, repeated, numeric).forEach(::assertUnreadable)

        assertNull(MediatorEnvelope.parse(escaped).deliveryId)
        assertNull(MediatorEnvelope.parse(repeated).deliveryId)
        assertEquals(repeated, MediatorEnvelope.parse(repeated).redeliveryKey)
        assertNull(MediatorEnvelope.parse(numeric).deliveryId)
    }

    @Test
    fun `should leave unreadable text that is not an object unchanged`() {
        // Given - a top-level array and plain text, each holding the member's characters
        val array = """[1e999,{"delivery_id":"d-1"}]"""
        val text = """not json "delivery_id":"d-1" {"""

        listOf(array, text).forEach { frame ->
            // When
            val parsed = MediatorEnvelope.parse(frame)

            // Then
            assertNull(parsed.deliveryId)
            assertEquals(frame, parsed.payload)
            assertEquals(frame, parsed.redeliveryKey)
        }
    }

    @Test
    fun `should key different stored messages apart`() {
        val other = JSONObject(jwe.toString()).put("ciphertext", "other-ciphertext")

        val one = MediatorEnvelope.parse("{\"json\":$jwe,\"delivery_id\":\"delivery-1\"}")
        val two = MediatorEnvelope.parse("{\"json\":$other,\"delivery_id\":\"delivery-1\"}")

        assertNotEquals(one.redeliveryKey, two.redeliveryKey)
    }

    // lane

    /** A bare JWE object, the shape of every direct frame of the mediator's. */
    private val bareJwe get() = jwe.toString()

    /** Queued shapes and frames that are not one JSON object: all main lane. */
    private val mainLaneFrames
        get() = listOf(
            "{\"delivery_id\":\"delivery-1\",\"json\":$jwe}",
            "{\"delivery_id\":\"delivery-1\",\"json\":\"packed-text\"}",
            "{\"json\":$jwe,\"delivery_id\":\"delivery-1\"}",
            "{\"json\":$jwe}",
            "{\"json\":\"packed-text\"}",
            "{\"delivery_id\":\"delivery-1\",\"lane\":\"call\",\"age_ms\":1840,\"json\":$jwe}",
            // org.json refuses this whole frame, and the key is still found in the text
            """{"protected":"eyJ","ciphertext":"c","x":1e999,"delivery_id":"delivery-1"}""",
            // whitespace between a key and its colon
            "{ \"json\" : $jwe }",
            "{\n\t\"delivery_id\"\r\n:\"delivery-1\",\"json\":\"p\"}",
        )

    /** Bare JSON objects with neither top-level key: all control lane. */
    private val controlLaneFrames
        get() = listOf(
            bareJwe,
            "  \n\t$bareJwe",
            "{}",
            // the keys inside a nested object or array, not at the top level
            "{\"protected\":\"eyJ\",\"header\":{\"delivery_id\":\"d-1\",\"json\":{}},\"ciphertext\":\"c\"}",
            "{\"protected\":\"eyJ\",\"recipients\":[{\"json\":\"x\"},{\"delivery_id\":\"d-1\"}]}",
            // the key's text inside a string value, escaped quotes included
            "{\"protected\":\"eyJ\",\"ciphertext\":\"\\\"delivery_id\\\":\\\"d-1\\\"\"}",
            // a top-level string value spelled exactly like a key
            "{\"protected\":\"json\",\"iv\":\"delivery_id\",\"ciphertext\":\"c\"}",
            // org.json refuses this frame, and the text holds neither key
            """{"protected":"eyJ","ciphertext":"c","x":1e999}""",
        )

    @Test
    fun `should route queued shapes to the main lane`() {
        mainLaneFrames.forEach { frame ->
            assertEquals(frame, MediatorEnvelope.Lane.MAIN, MediatorEnvelope.lane(frame))
        }
    }

    @Test
    fun `should route every text that is not one closed JSON object to the main lane`() {
        listOf(
            "Authentication failed: message is not a valid JWE",
            "f-ack",
            "",
            "   ",
            "[$jwe]",
            "\"$bareJwe\"",
            // an object that never closes, inside a string too
            "{\"protected\":\"eyJ\",\"ciphertext\":\"c\"",
            "{\"protected\":\"eyJ",
            "{\"protected\":{\"nested\":[1,2,3]}",
        ).forEach { frame ->
            assertEquals(frame, MediatorEnvelope.Lane.MAIN, MediatorEnvelope.lane(frame))
        }
    }

    @Test
    fun `should route a bare JSON object with neither key at the top level to the control lane`() {
        controlLaneFrames.forEach { frame ->
            assertEquals(frame, MediatorEnvelope.Lane.CONTROL, MediatorEnvelope.lane(frame))
        }
    }

    @Test
    fun `should leave a key spelled with escapes to the parse, which still reads it as a queued delivery`() {
        val escapedDeliveryId = "{\"delivery\\u005fid\":\"d-1\",\"protected\":\"eyJ\",\"ciphertext\":\"c\"}"
        val escapedJson = "{\"js\\u006fn\":$jwe}"

        listOf(escapedDeliveryId, escapedJson).forEach { frame ->
            assertEquals(frame, MediatorEnvelope.Lane.CONTROL, MediatorEnvelope.lane(frame))
            assertTrue(frame, MediatorEnvelope.parse(frame).isQueuedShape)
        }
        assertEquals("d-1", MediatorEnvelope.parse(escapedDeliveryId).deliveryId)
    }

    @Test
    fun `should agree with the parse on every JSON object, the escaped keys aside`() {
        mainLaneFrames.forEach { frame ->
            assertTrue(frame, MediatorEnvelope.parse(frame).isQueuedShape)
        }
        controlLaneFrames.forEach { frame ->
            assertFalse(frame, MediatorEnvelope.parse(frame).isQueuedShape)
        }
    }

    @Test
    fun `should never throw on a frame cut anywhere`() {
        val frame = "{\"delivery_id\":\"d\\\"1\",\"json\":$jwe,\"x\":[1,{\"y\":\"\\\\\"}]}"

        (0..frame.length).forEach { end ->
            MediatorEnvelope.lane(frame.substring(0, end))
            MediatorEnvelope.lane(frame.substring(end))
        }
    }

    // ACK body parsing

    @Test
    fun `should read every id out of an ACK body`() {
        val body = JSONObject().put(
            "ids",
            JSONArray().put("msg-1").put("msg-2"),
        ).toString()

        assertEquals(listOf("msg-1", "msg-2"), MediatorEnvelope.ackIds(body))
    }

    @Test
    fun `should return no ids when the ACK body has no ids field`() {
        val body = JSONObject().put("message", "cao").toString()

        assertTrue(MediatorEnvelope.ackIds(body).isEmpty())
    }

    @Test
    fun `should pass an unreadable frame on whole, with its delivery id, and read no ids from an unreadable body`() {
        val unreadable = """{"delivery_id":"d-1","ids":["a"],"json":""" + "[".repeat(100_000) + "]".repeat(100_000) + "}"

        val inbound = MediatorEnvelope.parse(unreadable)

        assertEquals("d-1", inbound.deliveryId)
        assertEquals(unreadable, inbound.payload)
        assertEquals(emptyList<String>(), MediatorEnvelope.ackIds(unreadable))
    }

    @Test
    fun `should return no ids when the ACK body is blank or unparseable`() {
        assertTrue(MediatorEnvelope.ackIds("").isEmpty())
        assertTrue(MediatorEnvelope.ackIds("not json at all").isEmpty())
    }

    // serialization trap

    /**
     * Documents *why* every `to` in this codebase is built with [JSONArray].
     *
     * `JSONObject.put(String, Any)` has no overload for a Kotlin list, so it falls through to
     * `String.valueOf(value)` and the recipient is written as the string `"[did:peer:…]"`.
     * The mediator deserializes `to` as `Option<Vec<String>>`, which such a string would fail.
     *
     * Scope, so this is not read as more than it is: today `NaviaManager.packMessage` reads only
     * `id`, `type` and `body` out of the JSON it is handed and takes the recipient from its own
     * parameter, so the `to` header never reaches the wire and reintroducing the list form would
     * NOT fail this test. This pins the org.json behaviour only — it becomes a real guard if and
     * when packMessage starts honouring the header.
     */
    @Test
    fun `should prove a Kotlin list serializes to a string and a JSONArray does not`() {
        val did = "did:peer:2.Ez6LSbysY2xFMRpGMhb7tFTLMpeuPRaqaWM8ecxnYuo1Ubg2M"

        val wrong = JSONObject().put("to", listOf(did))
        val right = JSONObject().put("to", JSONArray().put(did))

        // A round trip through the wire is what the mediator actually sees
        val wrongOnWire = JSONObject(wrong.toString())
        val rightOnWire = JSONObject(right.toString())

        assertNull("A Kotlin list must not survive as an array", wrongOnWire.optJSONArray("to"))
        assertEquals("[$did]", wrongOnWire.getString("to"))

        assertEquals(1, rightOnWire.optJSONArray("to")?.length())
        assertEquals(did, rightOnWire.getJSONArray("to").getString(0))
    }
}
