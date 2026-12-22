package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.domain.attachment.model.AttachmentCapabilities
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerFeatures
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [PeerFeaturesCodec] against the capability rules of `docs/protocols/attachments.md`, "What a whistle organisation takes".
 *
 * Runs under Robolectric for Android's `org.json`, the parser the inbound handlers hand the body
 * over in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class PeerFeaturesCodecTest {

    private val codec = PeerFeaturesCodec()

    // the happy path

    @Test
    fun `should read the example body of attachments md`() {
        // Given
        val body = JSONObject(EXAMPLE_BODY)

        // When
        val result = codec.parse(body)

        // Then
        val all = setOf(AttachmentKind.IMAGE, AttachmentKind.VIDEO, AttachmentKind.VOICE, AttachmentKind.FILE)
        assertEquals(
            PeerFeaturesParseResult.Valid(
                PeerFeatures(setOf(PeerFeatures.ATTACHMENTS_1), AttachmentCapabilities(all, all, 104_857_600L)),
            ),
            result,
        )
    }

    @Test
    fun `should accept an empty features list`() {
        val result = codec.parse(JSONObject("""{"features":[]}"""))

        assertEquals(PeerFeaturesParseResult.Valid(PeerFeatures(emptySet())), result)
    }

    @Test
    fun `should ignore unknown members of the body and of attachments`() {
        val body = JSONObject(
            """{"features":["attachments/1","later/2"],"v":9,"attachments":{"send":[],"receive":["image"],"max_bytes":5,"extra":true}}""",
        )

        val result = codec.parse(body)

        assertEquals(
            PeerFeaturesParseResult.Valid(
                PeerFeatures(setOf("attachments/1", "later/2"), AttachmentCapabilities(emptySet(), setOf(AttachmentKind.IMAGE), 5L)),
            ),
            result,
        )
    }

    @Test
    fun `should ignore a kind name it does not know and keep the rest`() {
        val body = JSONObject("""{"features":["attachments/1"],"attachments":{"send":["hologram"],"receive":["image","hologram"],"max_bytes":5}}""")

        val result = codec.parse(body) as PeerFeaturesParseResult.Valid

        assertEquals(emptySet<AttachmentKind>(), result.features.attachments?.send)
        assertEquals(setOf(AttachmentKind.IMAGE), result.features.attachments?.receive)
    }

    @Test
    fun `should ignore an attachments member when attachments 1 is not listed`() {
        val body = JSONObject("""{"features":[],"attachments":"not even an object"}""")

        val result = codec.parse(body)

        assertEquals(PeerFeaturesParseResult.Valid(PeerFeatures(emptySet())), result)
    }

    @Test
    fun `should accept a max_bytes above the largest padded size, to be clamped where it is used`() {
        val body = JSONObject("""{"features":["attachments/1"],"attachments":{"send":[],"receive":["file"],"max_bytes":9007199254740993}}""")

        val result = codec.parse(body) as PeerFeaturesParseResult.Valid

        assertEquals(9_007_199_254_740_993L, result.features.attachments?.maxBytes)
    }

    // features

    @Test
    fun `should accept 32 names and refuse 33`() {
        assertTrue(codec.parse(withNames(32)) is PeerFeaturesParseResult.Valid)
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.FEATURES), codec.parse(withNames(33)))
    }

    @Test
    fun `should accept a name of 32 characters and refuse one of 33 or an empty one`() {
        assertTrue(codec.parse(withName("a".repeat(32))) is PeerFeaturesParseResult.Valid)
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.NAME), codec.parse(withName("a".repeat(33))))
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.NAME), codec.parse(withName("")))
    }

    @Test
    fun `should count a name in characters, not in UTF-16 units`() {
        // 32 characters outside the Basic Multilingual Plane are 64 UTF-16 units
        assertTrue(codec.parse(withName("😀".repeat(32))) is PeerFeaturesParseResult.Valid)
    }

    @Test
    fun `should refuse a features entry that is not a string`() {
        val body = JSONObject("""{"features":["attachments/1",7]}""")

        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.NAME), codec.parse(body))
    }

    @Test
    fun `should refuse a body with no features member, or one that is not an array`() {
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.FEATURES), codec.parse(JSONObject("""{"v":1}""")))
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.FEATURES), codec.parse(JSONObject("""{"features":null}""")))
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.FEATURES), codec.parse(JSONObject("""{"features":"attachments/1"}""")))
    }

    // attachments

    @Test
    fun `should refuse attachments 1 listed without an attachments object`() {
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.ATTACHMENTS), codec.parse(JSONObject("""{"features":["attachments/1"]}""")))
        assertEquals(
            PeerFeaturesParseResult.Invalid(FeaturesRejection.ATTACHMENTS),
            codec.parse(JSONObject("""{"features":["attachments/1"],"attachments":[]}""")),
        )
    }

    @Test
    fun `should refuse a send or receive list that is missing or holds a non-string`() {
        assertEquals(
            PeerFeaturesParseResult.Invalid(FeaturesRejection.KINDS),
            codec.parse(JSONObject("""{"features":["attachments/1"],"attachments":{"receive":["image"],"max_bytes":1}}""")),
        )
        assertEquals(
            PeerFeaturesParseResult.Invalid(FeaturesRejection.KINDS),
            codec.parse(JSONObject("""{"features":["attachments/1"],"attachments":{"send":[],"receive":["image",1],"max_bytes":1}}""")),
        )
    }

    @Test
    fun `should refuse a max_bytes that is missing, negative, fractional or a string`() {
        listOf("", ",\"max_bytes\":-1", ",\"max_bytes\":1.5", ",\"max_bytes\":\"5\"", ",\"max_bytes\":1e3").forEach { member ->
            val body = JSONObject("""{"features":["attachments/1"],"attachments":{"send":[],"receive":[]$member}}""")

            assertEquals(member, PeerFeaturesParseResult.Invalid(FeaturesRejection.MAX_BYTES), codec.parse(body))
        }
    }

    // stored text

    @Test
    fun `should refuse an empty object`() {
        assertEquals(PeerFeaturesParseResult.Invalid(FeaturesRejection.FEATURES), codec.parse(JSONObject("{}")))
    }

    private fun withNames(count: Int) = JSONObject().put("features", JSONArray((1..count).map { "n/$it" }))

    private fun withName(name: String) = JSONObject().put("features", JSONArray(listOf(name)))

    private companion object {
        const val EXAMPLE_BODY =
            """{"features":["attachments/1"],"attachments":{"send":["image","video","voice","file"],"receive":["image","video","voice","file"],"max_bytes":104857600}}"""
    }
}
