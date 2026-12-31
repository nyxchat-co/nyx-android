package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase.Outcome
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.ui.transfer.FakeReceiver
import com.nyx.nyxchat.ui.transfer.FakeSessions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The linked device's side of the history transfer: ask the main device, dial its code, file what arrives, say so. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class FetchHistoryUseCaseTest {

    private val requests: RootRequests = mock()
    private val archive: LinkArchive = mock()
    private val receiver = FakeReceiver()
    private val messages: MessageControlRepository = mock()
    private val arrival = FakeHistoryArrival()
    private var now = 1_000_000L
    private val useCase = FetchHistoryUseCase(requests, FakeSessions(receiver = receiver), archive, messages, arrival).apply { clock = { now } }

    private suspend fun fetch() = useCase(100)

    private suspend fun mainAnswers(vararg replies: RootRequests.Reply) {
        whenever(requests.askForHistory()).thenReturn(true)
        whenever(requests.historyAnswer(any())).thenReturn(replies.first(), *replies.drop(1).toTypedArray())
    }

    private fun code(qr: String) = RootRequests.Reply.Done(JSONObject().put("qr", qr))

    private fun filed() = BackupResult.Success(BackupSummary(records = 3, rows = 2, mediaFiles = 0, bytes = 10))

    @Test
    fun `the code the main device answers is dialled, the history filed and the main device told`() = runTest {
        mainAnswers(code("the-qr"))
        whenever(archive.restoreHistory(any(), any(), any())).thenReturn(filed())
        receiver.confirm()

        assertEquals(Outcome.Done, fetch())

        assertEquals("the-qr", receiver.scanned)
        assertTrue(receiver.acknowledged)
        assertTrue(arrival.arrived)
        verify(messages).applyParked()
    }

    @Test
    fun `a main device that is gone before it is told does not undo the arrival`() = runTest {
        mainAnswers(code("the-qr"))
        whenever(archive.restoreHistory(any(), any(), any())).thenReturn(filed())
        receiver.importedError = TransferException(TransferFailure.PeerClosed)
        receiver.confirm()

        assertEquals(Outcome.Done, fetch())

        assertTrue(arrival.arrived)
    }

    @Test
    fun `an ask with no answer stands across a restart and is repeated only hours later`() = runTest {
        mainAnswers(RootRequests.Reply.TimedOut)

        fetch()
        val restarted = FetchHistoryUseCase(requests, FakeSessions(receiver = receiver), archive, messages, arrival).apply { clock = { now } }
        restarted(100)
        verify(requests, times(1)).askForHistory()

        now += 7 * 60 * 60 * 1_000L
        restarted(100)
        verify(requests, times(2)).askForHistory()
    }

    @Test
    fun `a main device out of reach is dialled again under the same code, and asked for another only once that has run out`() = runTest {
        mainAnswers(code("first"), code("second"))
        receiver.connectError = TransferException(TransferFailure.Unreachable)
        fetch()
        fetch()
        verify(requests, times(1)).askForHistory()
        assertEquals("first", receiver.scanned)

        receiver.connectError = TransferException(TransferFailure.InvalidQr)
        fetch()

        verify(requests, times(2)).askForHistory()
        assertEquals("second", receiver.scanned)
    }

    @Test
    fun `the app lock waits for a transfer and not for an answer, and a try that is cancelled closes the connection`() = runTest {
        whenever(requests.askForHistory()).thenReturn(true)
        val answer = CompletableDeferred<RootRequests.Reply>()
        whenever(requests.historyAnswer(any())).doSuspendableAnswer { answer.await() }
        val run = launch { fetch() }
        runCurrent()
        assertFalse(useCase.underway)

        answer.complete(code("the-qr"))
        runCurrent()
        assertTrue(useCase.underway)
        assertFalse(receiver.cancelled)

        run.cancelAndJoin()
        assertFalse(useCase.underway)
        assertTrue(receiver.cancelled)
        assertFalse(arrival.arrived)
    }

    @Test
    fun `a main device that cannot listen means this device is not on its network, and nothing is dialled`() = runTest {
        mainAnswers(RootRequests.Reply.Failed("failed"))

        assertEquals(Outcome.NotOnNetwork, fetch())

        assertNull(receiver.scanned)
    }

    @Test
    fun `a main device that does not answer is reported as away`() = runTest {
        mainAnswers(RootRequests.Reply.TimedOut)

        assertEquals(Outcome.MainAway, fetch())
    }

    @Test
    fun `a main device that cannot be dialled on this network is reported as not on the network`() = runTest {
        mainAnswers(code("the-qr"))
        receiver.connectError = TransferException(TransferFailure.Unreachable)

        assertEquals(Outcome.NotOnNetwork, fetch())

        assertTrue(receiver.cancelled)
    }

    @Test
    fun `a history that cannot be filed is not acknowledged, so the main device is not told it arrived`() = runTest {
        mainAnswers(code("the-qr"))
        whenever(archive.restoreHistory(any(), any(), any())).thenReturn(BackupResult.Failed(BackupFailure.Corrupt))
        receiver.confirm()

        assertEquals(Outcome.Failed, fetch())

        assertFalse(receiver.acknowledged)
        assertFalse(arrival.arrived)
        assertTrue(receiver.cancelled)
        verify(archive, never()).createHistory(any(), any(), any())
    }
}
