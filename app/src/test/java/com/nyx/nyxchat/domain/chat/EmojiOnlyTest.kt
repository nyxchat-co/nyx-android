package com.nyx.nyxchat.domain.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

/** [EmojiOnly] against the shared vectors (`app/src/test/resources/emoji_only_vectors.json`, byte-copied to nyx-ios). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class EmojiOnlyTest {

    private val text: String = checkNotNull(javaClass.getResourceAsStream("/emoji_only_vectors.json")) { "fixture missing" }.use { String(it.readBytes(), Charsets.UTF_8) }

    @Test
    fun `should pin the fixture bytes`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        assertEquals("the fixture changed: update the pin here and the iOS copy", FIXTURE_SHA256, sha)
    }

    @Test
    fun `should count every vector as the fixture says`() {
        val vectors = JSONObject(text).getJSONArray("vectors")

        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)

            assertEquals(vector.getString("name"), vector.getInt("count"), EmojiOnly.count(vector.getString("text")))
        }
    }

    private companion object {
        const val FIXTURE_SHA256 = "55d288aa924cf34053d69b42fb7ee26122aff5e287148df50fb0f9e223481010"
    }
}
