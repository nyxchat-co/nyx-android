package com.nyx.nyxchat.utils.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [Logger.sanitize] - the last line of defence that keeps DIDs, nonces,
 * message bodies and credentials out of logcat.
 *
 * These assert the redaction contract itself. They are not a licence to log secrets: call
 * sites are still expected to keep sensitive values out of the message they hand over.
 */
class LoggerSanitizeTest {
    private companion object {
        /**
         * The bound on a long message: a few milliseconds of work once the message is cut, against
         * some twenty seconds for the URL pattern, quadratic in a message it reads whole.
         */
        const val LONG_MESSAGE_TIMEOUT_MS = 2_000L

        const val SMALL_STACK_BYTES = 256L * 1024
    }

    // region DIDs

    @Test
    fun `should truncate a peer DID to its first twelve characters`() {
        // Given a full did:peer identifier as Navia produces them
        val message = "Packing message for did:peer:2.Ez6LSghwSEmVQKmpNXcgLwzPrsHvbNbxJKQNvg"

        // When
        val sanitized = Logger.sanitize(message)

        // Then the method prefix survives for diagnosis, the key material does not
        assertEquals("Packing message for did:peer:2.E…", sanitized)
        assertFalse(sanitized.contains("Ez6LSghwSEmVQKmp"))
    }

    @Test
    fun `should truncate every DID when a message carries more than one`() {
        // Given a sender and a recipient in the same line
        val message = "did:key:z6MkhaXgBZDvotDkL5257faizt -> did:peer:2.Ez6LSghwSEmVQKmpNXcg"

        // When
        val sanitized = Logger.sanitize(message)

        // Then both are cut down
        assertEquals("did:key:z6Mk… -> did:peer:2.E…", sanitized)
    }

    @Test
    fun `should leave a DID shorter than the prefix length untouched`() {
        // Given a DID with no material left to hide, no misleading ellipsis is appended
        assertEquals("did:ex:a", Logger.sanitize("did:ex:a"))
    }

    // endregion

    // region Nonces and key material

    @Test
    fun `should redact a thirty two character hex nonce`() {
        // Given a 128-bit nonce rendered as hex
        val message = "Derived nonce a1b2c3d4e5f60718293a4b5c6d7e8f90 for envelope"

        // When
        val sanitized = Logger.sanitize(message)

        // Then
        assertEquals("Derived nonce [REDACTED] for envelope", sanitized)
    }

    @Test
    fun `should redact a sixty four character hex key`() {
        // Given a 256-bit key - longer hex runs are covered by the same rule
        val key = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"

        // When
        val sanitized = Logger.sanitize("seed material $key")

        // Then
        assertFalse(sanitized.contains(key))
        assertTrue(sanitized.contains("[REDACTED]"))
    }

    @Test
    fun `should leave a short hex run alone`() {
        // Given 21 hex characters - below the 22-character base64url threshold, so it is ordinary diagnostics
        val message = "trace a1b2c3d4e5f60718293"

        // When / Then
        assertEquals(message, Logger.sanitize(message))
    }

    // endregion

    // region Blob ids, handles, keys and grants (docs/protocols/attachments.md, "Mediator control frames and transport")

    @Test
    fun `should redact a base64url run of twenty two characters`() {
        // Given a blob id: base64url of 16 bytes
        assertEquals("blob [REDACTED] fetched", Logger.sanitize("blob 0m2JeFP9JgrI1NtrYYWwSg fetched"))
    }

    @Test
    fun `should keep an exception's type name, which is what triage reads`() {
        val message = "App lock cleanup failed: TimeoutCancellationException, SSLPeerUnverifiedException, StackOverflowError"

        assertEquals(message, Logger.sanitize(message))
    }

    @Test
    fun `should still redact a base64url run that only ends like a type name`() {
        assertEquals("[REDACTED]", Logger.sanitize("0m2JeFP9JgrI1NtrYYWwSgException"))
        assertEquals("[REDACTED]", Logger.sanitize("Zq3k_9LmNoPqRsTuVwXy12Error"))
    }

    @Test
    fun `should leave a base64url run of twenty one characters alone`() {
        val message = "trace 0m2JeFP9JgrI1NtrYYWwS"

        assertEquals(message, Logger.sanitize(message))
    }

    @Test
    fun `should redact a base64url key or token of forty three characters with dashes and underscores`() {
        val message = "grant IbGtcPcjVvHvyEq8xfIIUx4tg0igtWQRKUkVQk8K1Cc and eE32g8w87jw06pmft45JT61b-NaNkssqsFg0fl56Mdc"

        assertEquals("grant [REDACTED] and [REDACTED]", Logger.sanitize(message))
    }

    @Test
    fun `should redact a UUID request id`() {
        assertEquals("answered [REDACTED]", Logger.sanitize("answered 7a877a9b-64b4-4a4c-bee8-208da66243fe"))
    }

    @Test
    fun `should redact a relay handle inside a path`() {
        assertEquals("PUT /blob/v1/[REDACTED]", Logger.sanitize("PUT /blob/v1/ls4mZPN6trddg7k7TcC_39"))
    }

    @Test
    fun `should redact the value of every JSON-quoted secret name, short or long`() {
        assertEquals("""{"key":"[REDACTED]"}""", Logger.sanitize("""{"key":"short"}"""))
        assertEquals("""{"token":"[REDACTED]"}""", Logger.sanitize("""{"token" : "t0k"}"""))
        assertEquals("""{"url":"[REDACTED]"}""", Logger.sanitize("""{"url":"/blob/v1/x"}"""))
        assertEquals("""{"upload_id":"[REDACTED]"}""", Logger.sanitize("""{"upload_id":"AB-cd"}"""))
        assertEquals("""{"blob":"[REDACTED]","n":1}""", Logger.sanitize("""{"blob":"b1","n":1}"""))
        assertEquals("""{"digest":"[REDACTED]"}""", Logger.sanitize("""{"digest":"d"}"""))
        assertEquals("""{"nonce":"[REDACTED]"}""", Logger.sanitize("""{"nonce":"n"}"""))
        assertEquals("""{"session":"[REDACTED]"}""", Logger.sanitize("""{"session":"s"}"""))
    }

    @Test
    fun `should redact a JSON-quoted value that carries escaped quotes, and a non-string value`() {
        assertEquals("""{"token":"[REDACTED]","v":1}""", Logger.sanitize("""{"token":"a\"b\\","v":1}"""))
        assertEquals("""{"key":"[REDACTED]"}""", Logger.sanitize("""{"key":12345}"""))
    }

    @Test
    fun `should match JSON-quoted names regardless of case`() {
        assertEquals("""{"URL":"[REDACTED]"}""", Logger.sanitize("""{"URL":"https://x"}"""))
    }

    @Test
    fun `should redact the query of a URL, where signatures and upload ids travel`() {
        val message = "GET https://storage.googleapis.com/nyx/o?uploadType=resumable&X-Goog-Credential=sa%40p.iam&X-Goog-Expires=120 failed"

        assertEquals("GET https://storage.googleapis.com/nyx/o?[REDACTED] failed", Logger.sanitize(message))
    }

    @Test
    fun `should redact an unquoted upload id`() {
        assertEquals("resume [REDACTED]", Logger.sanitize("resume upload_id=AB12"))
    }

    @Test
    fun `should leave no blob id, key, URL, upload id or token of a grant reply`() {
        // Given the blob-upload-grant of docs/protocols/attachments.md, "Mediator control frames and transport", as a reply body would carry it
        val reply = """{"request_id":"7a877a9b-64b4-4a4c-bee8-208da66243fe","blob":"0m2JeFP9JgrI1NtrYYWwSg","transport":"gcs",""" +
            """"url":"https://storage.googleapis.com/upload/storage/v1/b/nyx-blobs/o?uploadType=resumable&upload_id=ABPtcPoAx1","valid_for":518400,"retention_days":30}"""
        val relay = """{"request_id":"r-1","blob":"iy7Z1u_E9jHEhjwiMU7tpg","transport":"relay","url":"/blob/v1/Zq3k_9LmNoPqRsTuVwXy12",""" +
            """"token":"ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo","valid_for":86400}"""

        // When
        val sanitized = Logger.sanitize(reply) + Logger.sanitize(relay)

        // Then
        listOf(
            "7a877a9b-64b4-4a4c-bee8-208da66243fe",
            "0m2JeFP9JgrI1NtrYYWwSg",
            "iy7Z1u_E9jHEhjwiMU7tpg",
            "storage.googleapis.com",
            "upload_id=",
            "ABPtcPoAx1",
            "/blob/v1/",
            "Zq3k_9LmNoPqRsTuVwXy12",
            "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo",
        ).forEach { secret -> assertFalse("$secret survived: $sanitized", sanitized.contains(secret)) }
    }

    @Test
    fun `should leave no blob id, key or digest of a descriptor`() {
        // Given the descriptor body of docs/protocols/attachments.md, "Descriptor: `navia-media/1.0/attachment`"
        val descriptor = """{"v":1,"text":"The second page is the one I meant.","items":[{"kind":"image","media_type":"image/jpeg",""" +
            """"blob":"0m2JeFP9JgrI1NtrYYWwSg","alg":"nyx-blob-1","key":"IbGtcPcjVvHvyEq8xfIIUx4tg0igtWQRKUkVQk8K1Cc",""" +
            """"digest":"0EzqLI0KSMAXuh09IQHD1nDfY5H7837mUxm8pQ0jLzc","size":482113,"padded_size":483328,"width":1920,"height":1440},""" +
            """{"kind":"file","media_type":"application/pdf","filename":"Q3 report.pdf","blob":"iy7Z1u_E9jHEhjwiMU7tpg","alg":"nyx-blob-1",""" +
            """"key":"eE32g8w87jw06pmft45JT61b-NaNkssqsFg0fl56Mdc","digest":"vliIjxcud2JJAaIEwZgq-SwF3GKgXbMoOl8RdOZaros","size":30000,"padded_size":30720}]}"""

        // When
        val sanitized = Logger.sanitize(descriptor)

        // Then
        listOf(
            "0m2JeFP9JgrI1NtrYYWwSg",
            "iy7Z1u_E9jHEhjwiMU7tpg",
            "IbGtcPcjVvHvyEq8xfIIUx4tg0igtWQRKUkVQk8K1Cc",
            "eE32g8w87jw06pmft45JT61b-NaNkssqsFg0fl56Mdc",
            "0EzqLI0KSMAXuh09IQHD1nDfY5H7837mUxm8pQ0jLzc",
            "vliIjxcud2JJAaIEwZgq-SwF3GKgXbMoOl8RdOZaros",
        ).forEach { secret -> assertFalse("$secret survived: $sanitized", sanitized.contains(secret)) }
    }

    @Test
    fun `should still truncate a DID rather than redact its key material wholesale`() {
        // The base64url rule runs after the DID truncation, so a DID keeps its method prefix
        assertEquals("did:peer:2.E… and [REDACTED]", Logger.sanitize("did:peer:2.Ez6LSghwSEmVQKmpNXcgLwzPrsHvbNbxJKQNvg and 0m2JeFP9JgrI1NtrYYWwSg"))
    }

    // endregion

    // region Message bodies

    @Test
    fun `should redact everything after a body marker`() {
        // Given a plaintext DIDComm body spilled into a log line
        val message = "Unpacked message body: meet me at the usual place"

        // When
        val sanitized = Logger.sanitize(message)

        // Then
        assertEquals("Unpacked message [REDACTED]", sanitized)
    }

    @Test
    fun `should redact a JSON body field`() {
        // Given the JSON shape UniFFI hands back
        val message = """{"id":"abc","body":"meet me at the usual place"}"""

        // When
        val sanitized = Logger.sanitize(message)

        // Then nothing of the body survives
        assertFalse(sanitized.contains("meet me"))
        assertTrue(sanitized.contains("[REDACTED]"))
    }

    @Test
    fun `should redact a capitalised Body marker`() {
        // Given the header-style spelling
        assertEquals("[REDACTED]", Logger.sanitize("Body: sensitive contents"))
    }

    @Test
    fun `should redact body contents that span multiple lines`() {
        // Given a multi-line body, redaction runs to the end rather than stopping at the newline
        val message = "body: first line\nsecond line\nthird line"

        // When
        val sanitized = Logger.sanitize(message)

        // Then
        assertEquals("[REDACTED]", sanitized)
        assertFalse(sanitized.contains("second line"))
    }

    // endregion

    // region Credentials

    @Test
    fun `should redact a six digit PIN`() {
        assertEquals("User entered [REDACTED]", Logger.sanitize("User entered 123456"))
    }

    @Test
    fun `should redact token password and secret values`() {
        assertEquals("Authorization [REDACTED]", Logger.sanitize("Authorization token=abc123xyz"))
        assertEquals("[REDACTED]", Logger.sanitize("password: hunter2"))
        assertEquals("[REDACTED]", Logger.sanitize("secret = swordfish"))
    }

    @Test
    fun `should redact key and seed values`() {
        assertEquals("routing [REDACTED]", Logger.sanitize("routing key: Z6MkhaXgBZDvotDk"))
        assertEquals("[REDACTED]", Logger.sanitize("seed=0011223344556677"))
    }

    // endregion

    @Test
    fun `should leave a message with no sensitive data unchanged`() {
        // Given an ordinary diagnostic line
        val message = "Navia initialized successfully"

        // When / Then
        assertEquals(message, Logger.sanitize(message))
    }

    @Test
    fun `should leave an empty message unchanged`() {
        assertEquals("", Logger.sanitize(""))
    }

    // region Long messages

    @Test(timeout = LONG_MESSAGE_TIMEOUT_MS)
    fun `should sanitize a JSON member value of two hundred thousand characters, and the exception that echoes it`() {
        // Given what org.json echoes when a peer puts an object where a string belongs
        val message = """{"url":"${"a".repeat(200_000)}"}"""

        // When
        val sanitized = Logger.sanitize(message)
        val described = Logger.describeThrowable(IllegalStateException(message))

        // Then the cut falls inside the value, whose run goes with it, and the open value is redacted
        assertEquals("""{"url":"[REDACTED]"…""", sanitized)
        assertEquals("""IllegalStateException: {"url":"[REDACTED]"…""", described)
    }

    @Test(timeout = LONG_MESSAGE_TIMEOUT_MS)
    fun `should sanitize a token of two hundred thousand characters of repeated http schemes in bounded time`() {
        // Given a token every scheme of which the URL pattern starts from and reads to the end
        val message = "http://".repeat(200_000 / 7)

        // When
        val sanitized = Logger.sanitize(message)

        // Then
        assertTrue(sanitized.length <= Logger.MAX_MESSAGE_LENGTH + 1)
        assertTrue(sanitized.endsWith("…"))
    }

    @Test
    fun `should read a JSON string value as long as the limit allows on a small stack`() {
        // Given escaped slashes, as org.json writes a URL, between runs of plain characters,
        // short of the limit so the whole value reaches the pattern
        val message = "{\"url\":\"${"abc\\/".repeat(780)}\",\"n\":1}"
        assertTrue(message.length <= Logger.MAX_MESSAGE_LENGTH)

        // When
        val sanitized = onSmallStack { Logger.sanitize(message) }

        // Then
        assertEquals("{\"url\":\"[REDACTED]\",\"n\":1}", sanitized)
    }

    @Test
    fun `should cut a message over the limit and end it in an ellipsis, and leave one at the limit whole`() {
        val atLimit = "word ".repeat(Logger.MAX_MESSAGE_LENGTH / 5)

        assertEquals(atLimit, Logger.sanitize(atLimit))
        assertEquals("$atLimit…", Logger.sanitize(atLimit + "word ".repeat(1_000)))
    }

    @Test
    fun `should drop the head of a secret the cut falls inside, and keep a word that ends at the cut`() {
        // Given ten characters before the cut: of a blob id, or a whole word
        val filler = " ".repeat(Logger.MAX_MESSAGE_LENGTH - 10)

        // When / Then the head of the blob id, too short to be recognised, goes
        assertEquals("$filler…", Logger.sanitize("${filler}0m2JeFP9JgrI1NtrYYWwSg fetched"))
        assertEquals("${filler}attachment…", Logger.sanitize("${filler}attachment failed"))
    }

    @Test
    fun `should redact a JSON string value the cut leaves open, a backslash last included`() {
        // Given a cut right after a backslash of a URL org.json escaped, and one inside a relay handle
        val heads = mapOf(
            "{\"url\":\"https:\\/\\/storage.googleapis.com\\/upload\\" to "/storage\\/v1\"}",
            "{\"url\":\"/blob/v1/Zq3k" to "_9LmNoPqRsTuVwXy12\"}",
        )

        heads.forEach { (head, tail) ->
            val filler = " ".repeat(Logger.MAX_MESSAGE_LENGTH - head.length)

            // When
            val sanitized = Logger.sanitize(filler + head + tail)

            // Then
            assertEquals(head, "$filler{\"url\":\"[REDACTED]\"…", sanitized)
        }
    }

    /**
     * Runs [block] on a thread with a [SMALL_STACK_BYTES] stack, where a pattern that recurses once
     * per character overflows within a few hundred, and hands back its result or rethrows its failure.
     */
    private fun <T> onSmallStack(block: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread(null, { result = runCatching(block) }, "small-stack", SMALL_STACK_BYTES)
        thread.start()
        thread.join(LONG_MESSAGE_TIMEOUT_MS)
        return requireNotNull(result) { "the block did not finish" }.getOrThrow()
    }

    // endregion

    // region Throwables

    @Test
    fun `should sanitize the exception message when describing a throwable`() {
        // Given an exception whose message carries a DID, as org.json and DidCommException
        // routinely do - in release this replaces the raw stack trace
        val throwable = IllegalStateException("pack failed for did:peer:2.Ez6LSghwSEmVQKmp")

        // When
        val described = Logger.describeThrowable(throwable)

        // Then the type survives for triage, the identifier does not
        assertEquals("IllegalStateException: pack failed for did:peer:2.E\u2026", described)
    }

    @Test
    fun `should redact a message body carried in an exception message`() {
        // Given a parser echoing the offending document back
        val throwable = IllegalArgumentException("bad value at body: meet me at the docks")

        // When
        val described = Logger.describeThrowable(throwable)

        // Then
        assertEquals("IllegalArgumentException: bad value at [REDACTED]", described)
        assertFalse(described.contains("docks"))
    }

    @Test
    fun `should describe a throwable with no message by type alone`() {
        // Given an exception with no message, no dangling separator is emitted
        assertEquals("NullPointerException", Logger.describeThrowable(NullPointerException()))
    }

    // endregion
}
