package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeviceFramesTest {

    private val otk = ByteArray(PeerBundle.KEY_BYTES) { 1 }
    private val kem = ByteArray(PeerBundle.KEM_BYTES) { 2 }

    private fun bundle(owner: String = "did:peer:d1") = JSONObject()
        .put("owner", owner)
        .put("otk", Base64Url.encode(otk))
        .put("kem", Base64Url.encode(kem))
        .put("caps", 1)

    private fun row(list: String = Base64Url.encode(ByteArray(40)), bundles: List<JSONObject> = emptyList()) = JSONObject().put("list", list).put("bundles", JSONArray(bundles))

    @Test
    fun `a devices body reads back as it was written`() {
        val frame = DevicesFrame(ByteArray(40) { 5 }, listOf(DeviceBundle("did:peer:d1", otk, kem, 1)))

        val read = DeviceFrames.parseDevices(DeviceFrames.devicesBody(frame))!!

        assertArrayEquals(frame.list, read.list)
        assertEquals("did:peer:d1", read.bundles.single().owner)
        assertArrayEquals(kem, read.bundles.single().kem)
    }

    @Test
    fun `a devices body that is not a list with at most four whole bundles is dropped`() {
        val refused = mapOf(
            "no body" to null,
            "no list" to JSONObject().put("bundles", JSONArray()),
            "list not base64url" to row(list = "not base64!"),
            "empty list" to row(list = ""),
            "list too long" to row(list = Base64Url.encode(ByteArray(DeviceFrames.MAX_LIST_BYTES + 1))),
            "five bundles" to row(bundles = List(5) { bundle("did:peer:d$it") }),
            "bundle without an owner" to row(bundles = listOf(bundle().also { it.remove("owner") })),
            "short one-time key" to row(bundles = listOf(bundle().put("otk", Base64Url.encode(ByteArray(31))))),
            "short ML-KEM key" to row(bundles = listOf(bundle().put("kem", Base64Url.encode(ByteArray(10))))),
            "caps out of a byte" to row(bundles = listOf(bundle().put("caps", 256))),
        )

        for ((case, body) in refused) assertNull(case, DeviceFrames.parseDevices(body))
        assertNotNull(DeviceFrames.parseDevices(row(bundles = List(4) { bundle("did:peer:d$it") })))
    }

    @Test
    fun `a spare body reads back as it was written and a short key is dropped`() {
        val read = DeviceFrames.parseSpare(DeviceFrames.spareBody(SpareFrame(otk, kem, 7)))!!

        assertArrayEquals(otk, read.otk)
        assertEquals(7, read.caps)
        assertNull(DeviceFrames.parseSpare(DeviceFrames.spareBody(SpareFrame(otk, ByteArray(3), 7))))
    }
}
