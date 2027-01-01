package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.domain.devices.CloseAnswer
import com.nyx.nyxchat.domain.devices.CloseResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediatorDidCloserTest {

    private fun read(result: ControlResult, sent: Int = 3) = when (val answer = MediatorDidCloser.answerOf(result, sent)) {
        is CloseAnswer.Answered -> "${answer.results} ${answer.retryAfterSeconds}"
        is CloseAnswer.RateLimited -> "rate ${answer.retryAfterSeconds}"
        is CloseAnswer.Unavailable -> "unavailable ${answer.retryAfterSeconds}"
        CloseAnswer.NotTaken -> "not taken"
    }

    @Test
    fun `a frame is given longer than the 20 s the mediator may take over it`() = runTest {
        val control: MediatorControlClient = mock { onBlocking { request(any(), any(), any(), any(), anyOrNull(), any()) } doReturn ControlResult.Acked }

        MediatorDidCloser(control, { mock() }).close(listOf(ByteArray(4)), null)

        verify(control).request(any(), any(), any(), any(), anyOrNull(), eq(25_000L))
    }

    @Test
    fun `only a did-closed with one result for each closing settles any`() {
        val results = listOf(CloseResult.OK, CloseResult.INVALID, CloseResult.LATER)
        fun reply(body: String) = ControlResult.Replied("navia/1.0/did-closed", body)

        assertEquals("$results 1800", read(reply("""{"results":["ok","invalid","later"],"retry_after_s":1800}""")))
        // A result this app does not know leaves its closing owed
        assertEquals("[OK, LATER, LATER] null", read(reply("""{"results":["ok","new","later"]}""")))
        assertEquals("not taken", read(reply("""{"results":["ok"]}""")))
        assertEquals("not taken", read(reply("{}")))
        // The ACK of a mediator that does not serve the type
        assertEquals("not taken", read(ControlResult.Acked))
        assertEquals("rate 60", read(ControlResult.Nacked(NackCode.RATE_LIMITED, 60)))
        assertEquals("unavailable null", read(ControlResult.Nacked(NackCode.UNAVAILABLE, null)))
    }
}
