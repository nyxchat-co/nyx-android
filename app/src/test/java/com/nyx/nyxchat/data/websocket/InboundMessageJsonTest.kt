package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.domain.model.InboundBodySize
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [InboundMessageJson] — how an unpacked DIDComm body reaches the handlers.
 *
 * Since Navia AAR 1.3.3 the FFI hands a String body over as the text itself and an object or
 * array body as its compact JSON text (navia `rust/navia-core/src/ffi/conversions.rs`). These
 * tests pin that object and array text turns back into a [JSONObject] or a [JSONArray], while
 * every other body stays exactly the text that arrived: plain chat text, numbers, booleans and
 * chat text that happens to look like a JSON string literal, quotes and escapes included. The
 * `build` tests also pin the type gate: a basic chat message body stays the text that arrived
 * whatever it looks like, because `org.json` would read `[ok]` as `["ok"]` and `{a:1}` as
 * `{"a":1}`, and only the object-bodied types are parsed.
 *
 * The document carries no sender proof: Navia 2.0.0 hands over only a frame whose sender it
 * proved, so `from` is that sender and nothing in the document claims or denies it.
 *
 * Robolectric is required: with `isReturnDefaultValues = true` the plain-JVM `org.json` stubs
 * return defaults and every assertion here would pass vacuously.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class InboundMessageJsonTest {

    private companion object {
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val TYPE_DELIVERED = "https://didcomm.org/navia/1.0/delivered"
        const val TYPE_WHISTLE_ACCEPT = "https://didcomm.org/navia-whistle/2.0/accept"
        const val TYPE_FORWARD = "https://didcomm.org/routing/2.0/forward"
        const val FROM = "did:peer:2.EzSenderDid"
        const val TO = "did:peer:2.EzRecipientDid"
    }

    @Test
    fun `a body nested thousands of levels deep stays the text that arrived and does not crash`() {
        val deep = "[".repeat(10_000) + "]".repeat(10_000)
        val deepObject = "{\"a\":".repeat(10_000) + "1" + "}".repeat(10_000)

        assertEquals(deep, InboundMessageJson.bodyValue(deep))
        assertEquals(deepObject, InboundMessageJson.bodyValue(deepObject))
    }

    // bodyValue: strings

    @Test
    fun `should keep plain text and a JSON string literal as the text that arrived`() {
        // A chat whose real text is "quoted" arrives verbatim under 1.3.3; a typed backslash-n stays two
        // characters and a typed \" stays backslash plus quote
        val bodies = listOf(
            "Hello from Nyx Demo Desk",
            "\"quoted\"",
            "\"a\\nb\"",
            "\"line one\\nsaid \\\"hi\\\" \\u0161ta a\\/b\"",
            "\"\"",
            "  \"hi\"  ",
        )

        bodies.forEachIndexed { i, raw -> assertEquals("row $i", raw, InboundMessageJson.bodyValue(raw)) }
    }

    @Test
    fun `should keep a JSON string literal of JSON-looking or number-looking text as a String`() {
        for (raw in listOf("\"{\\\"a\\\":1}\"", "\"[1]\"", "\"123\"")) {
            val value = InboundMessageJson.bodyValue(raw)
            assertTrue("expected a String for $raw, got ${value.javaClass}", value is String)
            assertEquals(raw, value)
        }
    }

    // bodyValue: structures

    @Test
    fun `should parse an object body into a JSONObject`() {
        val value = InboundMessageJson.bodyValue("{\"ids\":[\"a\",\"b\"]}")

        assertTrue("expected a JSONObject, got ${value.javaClass}", value is JSONObject)
        assertEquals(2, (value as JSONObject).optJSONArray("ids")?.length())
    }

    @Test
    fun `should parse an array body into a JSONArray`() {
        val value = InboundMessageJson.bodyValue("[1,\"x\"]")

        assertTrue("expected a JSONArray, got ${value.javaClass}", value is JSONArray)
        assertEquals(2, (value as JSONArray).length())
        assertEquals("x", value.getString(1))
    }

    @Test
    fun `should parse an object body surrounded by whitespace`() {
        val value = InboundMessageJson.bodyValue("\n  {\"a\":1}  \t")

        assertTrue("expected a JSONObject, got ${value.javaClass}", value is JSONObject)
        assertEquals(1, (value as JSONObject).getInt("a"))
    }

    @Test
    fun `should parse an array body surrounded by whitespace`() {
        val value = InboundMessageJson.bodyValue("\t[1]\n")

        assertTrue("expected a JSONArray, got ${value.javaClass}", value is JSONArray)
        assertEquals(1, (value as JSONArray).getInt(0))
    }

    // bodyValue: text that stays text

    @Test
    fun `should keep number and literal looking text as the text typed`() {
        for (raw in listOf("123", "-1.5e3", "true", "false", "null")) {
            val value = InboundMessageJson.bodyValue(raw)
            assertTrue("expected a String for $raw, got ${value.javaClass}", value is String)
            assertEquals(raw, value)
        }
    }

    @Test
    fun `should keep empty, whitespace-only and string-looking text unchanged`() {
        val bodies = listOf("", "   ", "\"quoted\" and more", "\"unterminated", "\"a\" #\"", "'hi'")

        bodies.forEachIndexed { i, raw -> assertEquals("row $i", raw, InboundMessageJson.bodyValue(raw)) }
    }

    @Test
    fun `should keep text that only starts like a JSON structure unchanged`() {
        for (raw in listOf("{\"a\":1} tail", "{hi}", "hello", "[1, 2] and more")) {
            val value = InboundMessageJson.bodyValue(raw)
            assertTrue("expected a String for $raw, got ${value.javaClass}", value is String)
            assertEquals(raw, value)
        }
    }

    /**
     * Android's `JSONTokener.nextClean` returns U+0000 both at the end of the input and for a
     * literal U+0000, so a check built on it took an object followed by U+0000 for a whole object.
     */
    @Test
    fun `should keep a structure followed by U+0000 as the text that arrived`() {
        val bodies = listOf("{\"a\":1}\u0000rest", "{\"ids\":[\"m-1\"]}\u0000{}", "{\"a\":1}\u0000", "[1]\u0000")

        bodies.forEachIndexed { i, raw ->
            val value = InboundMessageJson.bodyValue(raw)
            assertTrue("row $i: expected a String, got ${value.javaClass}", value is String)
            assertEquals("row $i", raw, value)
        }
    }

    /** `JSONTokener.nextClean` also skips `#`, `//` and block comments after the value. */
    @Test
    fun `should keep a structure followed by a comment as the text that arrived`() {
        for (raw in listOf("{\"a\":1} // note", "{\"a\":1} # note", "{\"a\":1} /* note */", "[1]#x")) {
            val value = InboundMessageJson.bodyValue(raw)
            assertTrue("expected a String for $raw, got ${value.javaClass}", value is String)
            assertEquals(raw, value)
        }
    }

    // Navia AAR body contract

    /**
     * Pins the contract with Navia AAR 1.3.3, which hands a String body over verbatim (navia
     * `rust/navia-core/src/ffi/conversions.rs`), so the text the sender typed is exactly the text
     * the FFI delivers and exactly the text the handlers read. The unquoting the app ran for the
     * 1.3.2 `to_string` encoding would strip the quotes of the last two texts under this FFI and
     * turn the typed backslash-n into a newline; here both stay as typed.
     */
    @Test
    fun `chat text round-trips as typed under the AAR 1-3-3 FFI`() {
        val typedTexts = listOf("hello", "Hello from Nyx Demo Desk", "123", "true", "\"quoted\"", "\"a\\nb\"")
        for (typed in typedTexts) {
            // Given - the text the 1.3.3 FFI delivers for a String body is the typed text itself
            val ffiBody = typed

            // When
            val value = InboundMessageJson.bodyValue(ffiBody)

            // Then
            assertTrue("expected a String for $typed, got ${value.javaClass}", value is String)
            assertEquals(typed, value)
        }
    }

    // build

    @Test
    fun `should hand a plain chat body to optString as the text itself`() {
        val json = InboundMessageJson.build(
            id = "m-1",
            type = TYPE_CHAT,
            from = FROM,
            to = listOf(TO),
            body = "Hello from Nyx Demo Desk",
        ).toString()

        // Exactly how IncomingChatMessageHandler reads it
        assertEquals("Hello from Nyx Demo Desk", JSONObject(json).optString("body"))
    }

    @Test
    fun `should hand a chat body that is a JSON string literal to optString verbatim`() {
        for (raw in listOf("\"quoted\"", "\"a\\nb\"")) {
            val json = InboundMessageJson.build(
                id = "m-1",
                type = TYPE_CHAT,
                from = FROM,
                to = listOf(TO),
                body = raw,
            ).toString()

            // Exactly how IncomingChatMessageHandler reads it
            assertEquals(raw, JSONObject(json).optString("body"))
        }
    }

    @Test
    fun `should hand a chat body that looks like JSON to optString exactly as it arrived`() {
        val chatTexts = listOf(
            "[ok]",
            "[edited]",
            "{a:1}",
            "{\"url\": \"http://x\"}",
            "{ \"a\" : 1.0 }",
            "{\n  \"a\": [1, 2]\n}",
        )
        for (raw in chatTexts) {
            val json = InboundMessageJson.build(
                id = "m-1",
                type = TYPE_CHAT,
                from = FROM,
                to = listOf(TO),
                body = raw,
            ).toString()

            // Exactly how IncomingChatMessageHandler reads it
            assertEquals(raw, JSONObject(json).optString("body"))
        }
    }

    @Test
    fun `should keep an object-looking chat body as text when the type is the basic message`() {
        val raw = "{\"attachments\":[{\"id\":\"att-1\"}]}"

        val json = InboundMessageJson.build(
            id = "m-1",
            type = TYPE_CHAT,
            from = FROM,
            to = listOf(TO),
            body = raw,
        )

        val body = json.get("body")
        assertTrue("expected a String, got ${body.javaClass}", body is String)
        assertEquals(raw, body)
        assertNull(json.optJSONObject("body"))
        assertFalse(json.has("attachments"))
    }

    @Test
    fun `should keep a delivered receipt body readable as an object`() {
        val json = InboundMessageJson.build(
            id = "r-1",
            type = TYPE_DELIVERED,
            from = FROM,
            to = listOf(TO),
            body = "{\"ids\":[\"m-1\",\"m-2\"]}",
        ).toString()

        val ids = JSONObject(json).optJSONObject("body")?.optJSONArray("ids")
        assertEquals(2, ids?.length())
        assertEquals("m-1", ids?.getString(0))
    }

    @Test
    fun `should hand an object body followed by U+0000 to handlers as text`() {
        val raw = "{\"ids\":[\"m-1\"]}\u0000{}"
        val json = InboundMessageJson.build(
            id = "r-1",
            type = TYPE_DELIVERED,
            from = FROM,
            to = listOf(TO),
            body = raw,
        ).toString()

        // Exactly how IncomingDeliveredReceiptHandler and IncomingChatMessageHandler read it
        val parsed = JSONObject(json)
        assertNull(parsed.optJSONObject("body"))
        assertEquals(raw, parsed.optString("body"))
    }

    @Test
    fun `should keep a whistle accept body readable as an object`() {
        val json = InboundMessageJson.build(
            id = "a-1",
            type = TYPE_WHISTLE_ACCEPT,
            from = FROM,
            to = listOf(TO),
            body = "{\"org_id\":\"org_demo\",\"nonce\":\"n-123\"}",
        ).toString()

        assertEquals("n-123", JSONObject(json).optJSONObject("body")?.optString("nonce"))
    }

    @Test
    fun `should leave the attachments of a forward message inside its body`() {
        val json = InboundMessageJson.build(
            id = "f-1",
            type = TYPE_FORWARD,
            from = FROM,
            to = listOf(TO),
            body = "{\"next\":\"did:peer:2.Next\",\"attachments\":[{\"id\":\"att-1\"}]}",
        )

        // No handler reads a forward's attachments, so the document carries its body as it arrived
        assertFalse(json.has("attachments"))
        val attachments = json.optJSONObject("body")?.optJSONArray("attachments")
        assertEquals(1, attachments?.length())
        assertEquals("att-1", attachments?.optJSONObject(0)?.optString("id"))
    }

    @Test
    fun `should carry id, type and every recipient`() {
        val json = InboundMessageJson.build(
            id = "m-1",
            type = TYPE_CHAT,
            from = FROM,
            to = listOf(TO, "did:peer:2.EzSecondRecipient"),
            body = "hi",
        )

        assertEquals("m-1", json.getString("id"))
        assertEquals(TYPE_CHAT, json.getString("type"))
        assertEquals(FROM, json.getString("from"))
        val to = json.getJSONArray("to")
        assertEquals(2, to.length())
        assertEquals(TO, to.getString(0))
        assertEquals("did:peer:2.EzSecondRecipient", to.getString(1))
    }

    @Test
    fun `should omit from when the message has no sender`() {
        val json = InboundMessageJson.build(
            id = "m-1",
            type = TYPE_CHAT,
            from = null,
            to = listOf(TO),
            body = "hi",
        )

        assertFalse(json.has("from"))
    }

    // build: no sender proof

    @Test
    fun `should build a document with the sender and no proof fields`() {
        val json = JSONObject(
            InboundMessageJson.build(
                id = "r-1",
                type = TYPE_DELIVERED,
                from = FROM,
                to = listOf(TO),
                body = "{\"ids\":[\"m-1\"]}",
            ).toString(),
        )

        assertEquals(FROM, json.getString("from"))
        for (field in listOf("authenticated", "anonymous_sender", "encrypted_from_kid", "sign_from")) {
            assertFalse("$field must not be in the handler document", json.has(field))
        }
    }

    @Test
    fun `should keep the chat body gate`() {
        val chat = InboundMessageJson.build(id = "m-1", type = TYPE_CHAT, from = FROM, to = listOf(TO), body = "[ok]")
        val receipt = InboundMessageJson.build(id = "r-1", type = TYPE_DELIVERED, from = FROM, to = listOf(TO), body = "{\"ids\":[\"m-1\"]}")

        // The chat body stays the text that arrived, and the receipt body is still an object
        val chatBody = chat.get("body")
        assertTrue("expected a String, got ${chatBody.javaClass}", chatBody is String)
        assertEquals("[ok]", chatBody)
        assertEquals("m-1", receipt.optJSONObject("body")?.optJSONArray("ids")?.getString(0))
    }

    @Test
    fun `should write the mediator's received time into the handler document, and nothing without one`() {
        val with = InboundMessageJson.build("m-1", "https://example.org/protocols/basic/1.0/message", "did:peer:2.A", listOf("did:peer:2.B"), "hi", receivedAt = 1_700_000_000_000L)
        val without = InboundMessageJson.build("m-1", "https://example.org/protocols/basic/1.0/message", "did:peer:2.A", listOf("did:peer:2.B"), "hi")

        assertEquals(1_700_000_000_000L, with.getLong("received_at"))
        assertFalse(without.has("received_at"))
    }

    @Test
    fun `should render a document that claims nothing when a body cannot be written back`() {
        val document = InboundMessageJson.build(
            id = "m-1",
            type = "https://didcomm.org/navia/1.0/delivered",
            from = "did:peer:2.EzPeer",
            to = listOf("did:peer:2.EzOwn"),
            body = "{\"ids\":[\"a\",1e999]}",
        )

        val text = InboundMessageJson.render(document)

        assertFalse(JSONObject(text).has("type"))
    }

    // the body's size on the wire

    @Test
    fun `should carry the UTF-8 length of the body text for an object body`() {
        // Given - a number org.json cannot keep: its 60 digits come back as 1.0E-60
        val body = "{\"features\":[\"attachments/1\"],\"x\":0.000000000000000000000000000000000000000000000000000000000001}"

        val document = InboundMessageJson.build(
            id = "m-1",
            type = "https://didcomm.org/navia/1.0/features",
            from = FROM,
            to = listOf(TO),
            body = body,
        )

        // Then - the size is the text's, not the parsed body's
        assertEquals(body.toByteArray(Charsets.UTF_8).size, InboundBodySize.of(JSONObject(InboundMessageJson.render(document))))
        assertTrue(document.getJSONObject("body").toString().length < body.length)
    }

    @Test
    fun `should carry the UTF-8 length of a basic body with characters of several bytes`() {
        val text = "Zdravo šefe 😀 €"

        val document = InboundMessageJson.build(id = "m-2", type = TYPE_CHAT, from = FROM, to = listOf(TO), body = text)

        assertEquals(text.toByteArray(Charsets.UTF_8).size, InboundBodySize.of(document))
        assertEquals(text, document.getString("body"))
    }

    @Test
    fun `should read a body size only when it is a JSON integer of at least zero`() {
        assertEquals(12, InboundBodySize.of(JSONObject().put(InboundBodySize.FIELD_BODY_BYTES, 12)))
        assertNull(InboundBodySize.of(JSONObject().put(InboundBodySize.FIELD_BODY_BYTES, "12")))
        assertNull(InboundBodySize.of(JSONObject().put(InboundBodySize.FIELD_BODY_BYTES, 12.0)))
        assertNull(InboundBodySize.of(JSONObject().put(InboundBodySize.FIELD_BODY_BYTES, -1)))
        assertNull(InboundBodySize.of(JSONObject()))
    }
}
