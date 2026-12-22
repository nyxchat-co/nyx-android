package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.DidCommTypes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The delete frames against the shared vectors (`app/src/test/resources/delete_frames_fixture.json`,
 * which nyx-ios and the gateway read as well). A frame is a JSON document of `id`, `type`, `from`, `to`
 * (one DID) and `body`; `chat-delete` and the whistle `erase` carry an empty body, and a `group-leave`
 * carries `erase: true` only when the leaver asked for it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeleteFramesFixtureTest {

    private val fixture = JSONObject(checkNotNull(javaClass.getResourceAsStream("/delete_frames_fixture.json")).use { String(it.readBytes(), Charsets.UTF_8) })

    @Test
    fun `should build the chat-delete frame the fixture holds`() {
        val expected = fixture.getJSONObject("chat_delete")

        val built = ChatDeleteCodec.frameOf(
            from = expected.getString("from"),
            to = expected.getJSONArray("to").getString(0),
            id = expected.getString("id"),
        )

        assertEquals(expected.toString(), JSONObject(built).toString())
    }

    @Test
    fun `should name the types the fixture does`() {
        assertEquals(fixture.getJSONObject("chat_delete").getString("type"), ChatDeleteCodec.TYPE_CHAT_DELETE)
        assertEquals(fixture.getJSONObject("group_leave_plain").getString("type"), DidCommTypes.GROUP_LEAVE)
        assertEquals(fixture.getJSONObject("whistle_erase").getString("type"), DidCommTypes.WHISTLE_ERASE)
    }

    companion object {
        /** The fixture frame [name]'s `type`, `body` and key names: what a sent frame is compared on, its id and DIDs being its own. */
        fun shapeOf(frame: JSONObject): Triple<String, String, Set<String>> = Triple(frame.getString("type"), frame.getJSONObject("body").toString(), frame.keys().asSequence().toSet())
    }
}
