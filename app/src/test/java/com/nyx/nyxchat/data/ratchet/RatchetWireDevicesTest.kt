package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RatchetWireDevicesTest {

    private val tag = Base64Url.encode(ByteArray(8) { 4 })

    private fun inner(extra: JSONObject.() -> Unit): ByteArray = JSONObject()
        .put("id", "11111111-1111-4111-8111-111111111111")
        .put("type", "t")
        .put("body", "b")
        .apply(extra)
        .toString()
        .toByteArray()

    @Test
    fun `the outer body carries the device list in band and a body without one reads none`() {
        val list = ByteArray(30) { 3 }

        assertArrayEquals(list, RatchetWire.devicesOf(RatchetWire.outerBody(ByteArray(2), list)))
        assertNull(RatchetWire.devicesOf(RatchetWire.outerBody(ByteArray(2))))
        assertArrayEquals(ByteArray(2), RatchetWire.ctOf(RatchetWire.outerBody(ByteArray(2), list)))
    }

    @Test
    fun `the inner message carries dl only as the tag of eight bytes`() {
        val written = RatchetWire.parseInner(RatchetWire.innerBytes("11111111-1111-4111-8111-111111111111", "t", "b", 1L, dl = tag))
        assertEquals(tag, written!!.dl)

        val misread = mapOf(
            "none" to inner {},
            "not base64url" to inner { put("dl", "!!") },
            "seven bytes" to inner { put("dl", Base64Url.encode(ByteArray(7))) },
            "a number" to inner { put("dl", 5) },
        )
        for ((case, bytes) in misread) assertNull(case, RatchetWire.parseInner(bytes)!!.dl)
    }

    @Test
    fun `an unreadable outer body or inner message is none`() {
        val unreadable = """{"v":1,"ct":"AAA=","devices":"AAAA","id":"11111111-1111-4111-8111-111111111111","type":"t","body":"b","x":""" + "[".repeat(100_000)

        assertNull(RatchetWire.ctOf(unreadable))
        assertNull(RatchetWire.devicesOf(unreadable))
        assertNull(RatchetWire.parseInner(unreadable.toByteArray()))
    }
}
