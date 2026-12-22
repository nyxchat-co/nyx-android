package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase.Outcome
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.ui.transfer.FakeReceiver
import com.nyx.nyxchat.ui.transfer.FakeSessions
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The linked device's side of the history transfer: ask the main device, dial its code, file what arrives, say so. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class FetchHistoryUseCaseTest {

    private val requests: RootRequests = mock()
    private val archive: LinkArchive = mock()
    private val receiver = FakeReceiver()
    private val useCase = FetchHistoryUseCase(requests, FakeSessions(receiver = receiver), archive)

    private suspend fun mainAnswers(reply: RootRequests.Reply) = whenever(requests.ask(any(), any(), any())).thenReturn(reply)

    private fun filed() = BackupResult.Success(BackupSummary(records = 3, rows = 2, mediaFiles = 0, bytes = 10))

    @Test
    fun `the code the main device answers is dialled, the history filed and the main device told`() = runTest {
        mainAnswers(RootRequests.Reply.Done(JSONObject().put("qr", "the-qr")))
        whenever(archive.restoreHistory(any(), any(), any())).thenReturn(filed())
        receiver.confirm()

        assertEquals(Outcome.Done, useCase())

        assertEquals("the-qr", receiver.scanned)
        assertTrue(receiver.acknowledged)
    }

    @Test
    fun `a main device that cannot listen means this device is not on its network, and nothing is dialled`() = runTest {
        mainAnswers(RootRequests.Reply.Failed("failed"))

        assertEquals(Outcome.NotOnNetwork, useCase())

        assertNull(receiver.scanned)
    }

    @Test
    fun `a main device that does not answer is reported as away`() = runTest {
        mainAnswers(RootRequests.Reply.TimedOut)

        assertEquals(Outcome.MainAway, useCase())
    }

    @Test
    fun `a main device that cannot be dialled on this network is reported as not on the network`() = runTest {
        mainAnswers(RootRequests.Reply.Done(JSONObject().put("qr", "the-qr")))
        receiver.connectError = TransferException(TransferFailure.Unreachable)

        assertEquals(Outcome.NotOnNetwork, useCase())

        assertTrue(receiver.cancelled)
    }

    @Test
    fun `a history that cannot be filed is not acknowledged, so the main device is not told it arrived`() = runTest {
        mainAnswers(RootRequests.Reply.Done(JSONObject().put("qr", "the-qr")))
        whenever(archive.restoreHistory(any(), any(), any())).thenReturn(BackupResult.Failed(BackupFailure.Corrupt))
        receiver.confirm()

        assertEquals(Outcome.Failed, useCase())

        assertFalse(receiver.acknowledged)
        assertTrue(receiver.cancelled)
        verify(archive, never()).createHistory(any(), any(), any())
    }
}
