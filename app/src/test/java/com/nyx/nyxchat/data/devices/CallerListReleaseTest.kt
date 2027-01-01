package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

/** A live offer releases the device list its caller is owed, and nothing else does. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallerListReleaseTest {

    private class Case(
        val name: String,
        val released: Boolean,
        val signal: CallSignal = mock<CallSignal.Offer>(),
        val ageMs: Long = 0,
        val main: Boolean = true,
        val maximum: Boolean = false,
        val owed: Boolean = true,
    )

    @Test
    fun `only a live offer on the main device below Maximum releases a list that is owed`() = runTest {
        listOf(
            Case("a live offer", released = true, ageMs = 9_999),
            Case("an offer from the queue", released = false, ageMs = 10_000),
            Case("another signal", released = false, signal = mock<CallSignal.Answer>()),
            Case("on a linked device", released = false, main = false),
            Case("at Maximum", released = false, maximum = true),
            // A release with no row would stay, and the next list queued would leave by itself
            Case("no list owed", released = false, owed = false),
        ).forEach { case ->
            val outbox: ControlOutboxRepository = mock()
            val release = CallerListRelease(
                devices = { mock<DeviceDirectory> { onBlocking { isMain() } doReturn case.main } },
                mode = { mock<MaxAnonymityMode> { on { isOn() } doReturn case.maximum } },
                queued = { mock<MessageControlOutboxDao> { onBlocking { queuedAt(any(), any(), any(), any(), any()) } doReturn 1L.takeIf { case.owed } } },
                outbox = { outbox },
                scope = backgroundScope,
            )

            release.heard("chat", "did:caller-device", case.signal, case.ageMs)
            runCurrent()

            verify(outbox, if (case.released) times(1) else never()).releaseDevices("chat", "did:caller-device")
        }
    }
}
