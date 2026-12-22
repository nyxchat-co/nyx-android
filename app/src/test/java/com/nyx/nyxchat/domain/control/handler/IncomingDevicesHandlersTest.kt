package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.DevicesFrame
import com.nyx.nyxchat.domain.devices.SpareFrame
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingDevicesHandlersTest {

    private companion object {
        const val OUR = "did:peer:our"
        const val ROOT = "did:peer:root"
        const val DEVICE = "did:peer:device"
    }

    private val sender: ControlFrameSender = mock()
    private val repository: DeviceListsRepository = mock()
    private val devices = IncomingDevicesHandler(sender, repository)
    private val spares = IncomingSpareHandler(sender, repository)
    private val spareBody = DeviceFrames.spareBody(SpareFrame(ByteArray(PeerBundle.KEY_BYTES), ByteArray(PeerBundle.KEM_BYTES), 1))
    private val devicesBody = DeviceFrames.devicesBody(DevicesFrame(ByteArray(40), emptyList()))

    private suspend fun known() {
        val conversation = Conversation("c1", null, emptyList(), null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)
        whenever(sender.resolve(ROOT)).thenReturn(ControlFrameSender.Resolved(conversation, OUR))
        whenever(repository.applyRow(any(), any(), any())).thenReturn(true)
    }

    private fun frame(type: String, body: JSONObject?, via: String? = null) = JSONObject()
        .put("id", "m-1")
        .put("type", type)
        .put("from", ROOT)
        .put("to", JSONArray().put(OUR))
        .apply { if (via != null) put("via", via) }
        .apply { if (body != null) put("body", body) }
        .toString()

    @Test
    fun `a devices row from the root is applied under our DID in that chat`() = runTest {
        known()

        devices.handleMessage(frame(DeviceFrames.TYPE_DEVICES, devicesBody))

        verify(repository).applyRow(org.mockito.kotlin.eq(OUR), org.mockito.kotlin.eq(ROOT), argThat { list.size == 40 })
    }

    @Test
    fun `a devices row that came through a device, from an unknown sender or with no readable list changes nothing`() = runTest {
        known()
        val refused = mapOf(
            "through a device" to frame(DeviceFrames.TYPE_DEVICES, devicesBody, via = DEVICE),
            "unreadable body" to frame(DeviceFrames.TYPE_DEVICES, JSONObject().put("list", 5)),
            "no body" to frame(DeviceFrames.TYPE_DEVICES, null),
            "other type" to frame(DeviceFrames.TYPE_SPARE, devicesBody),
        )
        for ((_, message) in refused) devices.handleMessage(message)

        whenever(sender.resolve(ROOT)).thenReturn(null)
        devices.handleMessage(frame(DeviceFrames.TYPE_DEVICES, devicesBody))

        verify(repository, never()).applyRow(any(), any(), any())
    }

    @Test
    fun `a spare is kept for the device it came through, or for the root when it came from there`() = runTest {
        known()

        spares.handleMessage(frame(DeviceFrames.TYPE_SPARE, spareBody, via = DEVICE))
        spares.handleMessage(frame(DeviceFrames.TYPE_SPARE, spareBody))

        verify(repository).keepSpare(org.mockito.kotlin.eq(OUR), org.mockito.kotlin.eq(DEVICE), any())
        verify(repository).keepSpare(org.mockito.kotlin.eq(OUR), org.mockito.kotlin.eq(ROOT), any())
    }

    @Test
    fun `a spare with a short key or from an unknown sender is not kept`() = runTest {
        known()
        spares.handleMessage(frame(DeviceFrames.TYPE_SPARE, JSONObject(spareBody.toString()).put("kem", "AAAA")))
        whenever(sender.resolve(ROOT)).thenReturn(null)
        spares.handleMessage(frame(DeviceFrames.TYPE_SPARE, spareBody))

        verify(repository, never()).keepSpare(any(), any(), any())
    }
}
