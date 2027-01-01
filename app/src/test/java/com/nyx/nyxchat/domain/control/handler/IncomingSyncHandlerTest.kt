package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.data.sync.SyncApplier
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingSyncHandlerTest {

    private val applier: SyncApplier = mock()
    private val handler = IncomingSyncHandler(applier)

    private fun frame(type: String, from: String?) = JSONObject()
        .put("id", "5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11")
        .put("type", type)
        .apply { if (from != null) put("from", from) }
        .put("to", org.json.JSONArray().put("did:peer:ours"))
        .put("body", JSONObject().put("items", org.json.JSONArray()))
        .toString()

    @Test
    fun `a sync frame goes to the applier with the DID it came from and the one it came to`() = runTest {
        handler.handleMessage(frame(SyncWire.TYPE, "did:peer:link"))

        verify(applier).apply(org.mockito.kotlin.eq("did:peer:link"), org.mockito.kotlin.eq("did:peer:ours"), any(), org.mockito.kotlin.isNull())
    }

    @Test
    fun `the device a frame came through is named to the applier`() = runTest {
        handler.handleMessage(JSONObject(frame(SyncWire.TYPE, "did:peer:ours")).put("via", "did:peer:device").toString())

        verify(applier).apply(org.mockito.kotlin.eq("did:peer:ours"), org.mockito.kotlin.eq("did:peer:ours"), any(), org.mockito.kotlin.eq("did:peer:device"))
    }

    @Test
    fun `any other frame, and a sync frame with no sender, is left alone`() = runTest {
        handler.handleMessage(frame("https://didcomm.org/navia/1.0/profile", "did:peer:link"))
        handler.handleMessage(frame(SyncWire.TYPE, null))
        handler.handleMessage("not json")

        verify(applier, never()).apply(any(), any(), any(), anyOrNull())
    }
}
