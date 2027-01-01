package com.nyx.nyxchat.domain.call

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The wire body of `gcall-handled`, which both apps read and write alike. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallHandledBodyTest {

    private fun inner(body: Any?) = JSONObject().put("id", "m").put("body", body).toString()

    @Test
    fun `a word is written with these fields, and a group's carries its id`() {
        val group = JSONObject(CallHandledBody("g1", "c1", CallHandledHow.JOINED).encode())
        val direct = JSONObject(CallHandledBody(null, "c1", CallHandledHow.DECLINED).encode())

        assertEquals(setOf("group_id", "call_id", "how"), group.keys().asSequence().toSet())
        assertEquals(listOf("g1", "c1", "joined"), listOf("group_id", "call_id", "how").map(group::getString))
        assertEquals(setOf("call_id", "how"), direct.keys().asSequence().toSet())
        assertEquals("declined", direct.getString("how"))
    }

    @Test
    fun `a body is read as a string or an object, and anything short of the fields is no word`() {
        val declined = CallHandledBody(null, "c1", CallHandledHow.DECLINED)
        val text = """{"call_id":"c1","how":"declined"}"""
        val cases = listOf(
            inner(text) to declined,
            inner(JSONObject(text)) to declined,
            inner("""{"call_id":"c1","how":"joined","group_id":"g1","more":1}""") to CallHandledBody("g1", "c1", CallHandledHow.JOINED),
            inner("""{"how":"declined"}""") to null,
            inner("""{"call_id":"","how":"declined"}""") to null,
            inner("""{"call_id":7,"how":"declined"}""") to null,
            inner("""{"call_id":"c1","how":"answered"}""") to null,
            inner("""{"call_id":"c1","how":"declined","group_id":""}""") to null,
            inner("not json") to null,
            inner(null) to null,
            "not json" to null,
        )

        for ((inner, expected) in cases) assertEquals(inner, expected, CallHandledBody.parse(inner))
    }
}
