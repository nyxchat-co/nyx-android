package com.nyx.nyxchat.data.repository

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The erase the source sends is the gateway's fixture, byte for byte, addressed to the opener DID alone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleEraseTest {

    @Test
    fun `should build the erase exactly as the gateway fixture holds it`() {
        val fixture = checkNotNull(javaClass.getResourceAsStream("/whistle_erase_fixture.json")).use { String(it.readBytes(), Charsets.UTF_8) }.trim()
        val json = JSONObject(fixture)

        val built = eraseEnvelope(json.getString("id"), json.getString("from"), json.getJSONArray("to").getString(0))

        // org.json escapes slashes, which JSON allows; the fixture leaves them bare
        assertEquals(fixture, built.replace("\\/", "/"))
    }
}
