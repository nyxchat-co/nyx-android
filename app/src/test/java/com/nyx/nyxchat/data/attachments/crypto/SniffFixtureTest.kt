package com.nyx.nyxchat.data.attachments.crypto

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MediaSniffer] against the shared ZIP container vectors (`app/src/test/resources/sniff_fixture.json`,
 * `docs/protocols/attachments.md`, "On the device").
 *
 * The gateway commits the same file byte for byte as `tests/fixtures/sniff_fixture.json` and
 * checks its own sniffer against it, so the two sniffers name a ZIP container the same
 * way and the gateway's `Content-Disposition` extension agrees with what the app shows. The
 * vectors were written by [SniffFixtureGenerator], whose expected types are written out by hand.
 * Parsed with Gson rather than `org.json` so these tests run on a plain JVM.
 */
class SniffFixtureTest {

    private val bytes: ByteArray = SniffFixtureTest::class.java.classLoader
        ?.getResourceAsStream(RESOURCE)
        ?.use { it.readBytes() }
        ?: error("$RESOURCE is missing from the test resources")

    private val root: JsonObject = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject

    private val cases = root.getAsJsonArray("cases").map { it.asJsonObject }

    @Test
    fun `should be the committed fixture whose hash attachments md records`() {
        // The gateway commits this file byte for byte; a change here has to be made there too.
        assertEquals(FIXTURE_SHA256, NyxBlobReference.hex(NyxBlobReference.sha256(bytes)))
    }

    @Test
    fun `should be exactly what the generator writes`() {
        assertEquals(SniffFixtureGenerator.generate(), String(bytes, Charsets.UTF_8))
    }

    @Test
    fun `should read as many bytes as the sniffer does`() {
        assertEquals(MediaSniffer.HEAD_SIZE, root.get("head_size").asInt)
    }

    @Test
    fun `should pin every rule it lists with a case of its own name`() {
        val rules = root.getAsJsonObject("rules").keySet()
        val names = cases.map { it.get("name").asString }

        assertEquals(rules, cases.map { it.get("rule").asString }.toSet())
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `should sniff every case as the fixture says`() {
        cases.forEach { case ->
            // Given
            val name = case.get("name").asString
            val head = NyxBlobReference.unhex(case.get("head_hex").asString)
            val expected = case.get("expected_media_type").asString
            assertTrue("$name expects a type the sniffer has", SniffedType.entries.any { it.mediaType == expected })

            // When
            val sniffed = MediaSniffer.sniff(head)

            // Then
            assertEquals(name, expected, sniffed.mediaType)
        }
    }

    private companion object {
        const val RESOURCE = "sniff_fixture.json"

        /** Also recorded in `docs/protocols/attachments.md`, "On the device"; the organisation gateway pins the same value. */
        const val FIXTURE_SHA256 = "b9d95c2a087958fdd3b476314ee56a693684ea567845bbab25499de0e7ae59e7"
    }
}
