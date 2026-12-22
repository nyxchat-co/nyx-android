package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.control.MessageEditCodec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

/**
 * The `mentions` field against the shared vectors (`app/src/test/resources/mentions_fixture.json`,
 * written by `mentions_fixture_generator.py` and read byte for byte by nyx-ios): the structural
 * check on its own, in a body, in an edit, and what an encode writes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MentionsFixtureTest {

    private val text: String = checkNotNull(javaClass.getResourceAsStream("/$RESOURCE")) { "$RESOURCE missing" }.use { String(it.readBytes(), Charsets.UTF_8) }
    private val fixture = JSONObject(text)

    @Test
    fun `should pin the fixture bytes`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        assertEquals("the fixture changed: update the pin here and the iOS copy", FIXTURE_SHA256, sha)
    }

    @Test
    fun `should read every array to the verdict the generator gave it`() {
        for (case in cases("arrays")) {
            val label = case.getString("name")
            val mentions = case.get("mentions")
            val expected = if (case.getBoolean("valid")) entriesOf(mentions as JSONArray) else emptyList()

            assertEquals(label, expected, MentionsCodec.decode(mentions, case.getString("text")))
        }
    }

    @Test
    fun `should split every body the way the generator expects`() {
        for (case in cases("bodies")) {
            val label = case.getString("name")
            val expect = case.getJSONObject("expect")

            val split = ReplyToCodec.splitBody(case.getString("body"), isGroup = case.getBoolean("group"))

            assertEquals(label, expect.getString("text"), split.text)
            assertEquals(label, entriesOf(expect.getJSONArray("mentions")), split.mentions)
        }
    }

    @Test
    fun `should write every body as the generator spells it`() {
        for (case in cases("encode")) {
            val replyTo = case.optJSONObject("reply_to")?.let { ReplyToCodec.decode(it) }

            val body = ReplyToCodec.bodyOf(case.getString("text"), replyTo, mentions = entriesOf(case.getJSONArray("mentions")))

            assertEquals(case.getString("name"), case.getString("body"), body.toString())
        }
    }

    @Test
    fun `should read every edit to the mentions the generator expects`() {
        for (case in cases("edits")) {
            val frame = MessageEditCodec.parse(case.getJSONObject("body"))

            assertEquals(case.getString("name"), entriesOf(case.getJSONArray("expect_mentions")), frame?.mentions)
        }
    }

    @Test
    fun `should read a stored range that no longer fits its text as no mention`() {
        val stored = MentionsCodec.encodeStored(listOf(Mention(3, 4, "did:key:zB")))

        assertEquals(listOf(Mention(3, 4, "did:key:zB")), MentionsCodec.decodeStored(stored, "hi @Bob"))
        assertEquals(emptyList<Mention>(), MentionsCodec.decodeStored(stored, "hi"))
        assertEquals(emptyList<Mention>(), MentionsCodec.decodeStored("not json", "hi @Bob"))
    }

    private fun cases(key: String): List<JSONObject> = fixture.getJSONArray(key).let { array -> (0 until array.length()).map(array::getJSONObject) }

    private fun entriesOf(array: JSONArray): List<Mention> = (0 until array.length()).map {
        val entry = array.getJSONObject(it)
        Mention(entry.getInt("start"), entry.getInt("len"), entry.getString("did"))
    }

    private companion object {
        const val RESOURCE = "mentions_fixture.json"
        const val FIXTURE_SHA256 = "6487ff705ce4c9bba9d52a3e9f373931e25f991917ced01aabe515fc3e4ba4b6"
    }
}
