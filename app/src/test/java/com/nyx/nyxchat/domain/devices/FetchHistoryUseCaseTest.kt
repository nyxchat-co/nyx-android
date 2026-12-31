package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.data.transfer.AddressPolicy
import com.nyx.nyxchat.data.transfer.TransferEndpoint
import com.nyx.nyxchat.data.transfer.TransferQrPayload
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
import kotlinx.coroutines.awaitCancellation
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
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.net.InetAddress

/** The linked device's side of the history transfer: ask the main device, dial its code, file what arrives, say so. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class FetchHistoryUseCaseTest {

    private val requests: RootRequests = mock()
    private val archive: LinkArchive = mock()
    private val receiver = FakeReceiver()
    private val sessions = FakeSessions(receiver = receiver)
    private val messages: MessageControlRepository = mock()
    private val arrival = FakeHistoryArrival()
    private var now = 1_800_000_000_000L
    private var elapsedMs = 0L
    private val useCase = FetchHistoryUseCase(requests, sessions, archive, messages, arrival) { elapsedMs }.apply { clock = { now } }

    init {
        receiver.reads = { TransferQrPayload.parse(it, now, AddressPolicy.PrivateLan) != null }
    }

    private suspend fun fetch(byPerson: Boolean = false) = useCase(100, byPerson)

    private fun pass(seconds: Int) {
        now += seconds * 1_000L
        elapsedMs += seconds * 1_000L
    }

    /** What a main device that opened the transfer now shows; [n] tells two of them apart. */
    private fun qrText(n: Byte) = TransferQrPayload(
        addrs = listOf(TransferEndpoint(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 2)) as Inet4Address, 4000)),
        pk = ByteArray(32) { n },
        sid = ByteArray(16),
        psk = ByteArray(16),
        expMillis = now + TransferQrPayload.TTL_MILLIS,
    ).encode()

    private suspend fun mainIsAsked() {
        whenever(requests.askForHistory(any(), any())).doSuspendableAnswer {
            arrival.ask = HistoryAsk("ask-1", it.getArgument(1))
            true
        }
    }

    private suspend fun mainAnswers(vararg replies: RootRequests.Reply) {
        mainIsAsked()
        whenever(requests.historyAnswer(any())).thenReturn(replies.first(), *replies.drop(1).toTypedArray())
    }

    private fun code(qr: String) = RootRequests.Reply.Done(JSONObject().put("qr", qr), elapsedMs)

    private fun filed() = BackupResult.Success(BackupSummary(records = 3, rows = 2, mediaFiles = 0, bytes = 10))

    @Test
    fun `the code the main device answers is dialled and the history filed`() = runTest {
        mainAnswers(code(qrText(1)))
        whenever(archive.restoreHistory(any(), any(), any(), any())).thenReturn(filed())
        receiver.confirm()

        assertEquals(Outcome.Done, fetch())

        assertEquals(qrText(1), receiver.scanned)
        assertTrue(arrival.arrived)
        verify(messages).applyParked()
    }

    @Test
    fun `the connection is closed once all of the history is here, before it is filed`() = runTest {
        mainAnswers(code(qrText(1)))
        var closedWhenFiled = false
        whenever(archive.restoreHistory(any(), any(), any(), any())).doSuspendableAnswer {
            assertFalse(receiver.cancelled)
            it.getArgument<() -> Unit>(2)()
            closedWhenFiled = receiver.cancelled
            filed()
        }
        receiver.confirm()

        assertEquals(Outcome.Done, fetch())

        assertTrue(closedWhenFiled)
    }

    @Test
    fun `an ask with no answer stands across a restart and is repeated only hours later`() = runTest {
        mainAnswers(RootRequests.Reply.TimedOut)

        fetch()
        val restarted = FetchHistoryUseCase(requests, FakeSessions(receiver = receiver), archive, messages, arrival) { elapsedMs }.apply { clock = { now } }
        restarted(100, byPerson = false)
        verify(requests, times(1)).askForHistory(any(), any())

        now += 7 * 60 * 60 * 1_000L
        restarted(100, byPerson = false)
        verify(requests, times(2)).askForHistory(any(), any())
    }

    @Test
    fun `a main device out of reach is dialled under the same code for as long as it listens, and then asked for another`() = runTest {
        val first = qrText(1)
        mainAnswers(code(first))
        receiver.connectError = TransferException(TransferFailure.Unreachable)
        fetch()
        pass(119)
        fetch()
        verify(requests, times(1)).askForHistory(any(), any())
        assertEquals(first, receiver.scanned)

        pass(1)
        val second = qrText(2)
        mainAnswers(code(second))
        fetch()

        verify(requests, times(2)).askForHistory(any(), any())
        assertEquals(second, receiver.scanned)
    }

    @Test
    fun `a code that lay here longer than the main device listens is not dialled, and another is asked for at once`() = runTest {
        val late = code(qrText(1))
        val fresh = qrText(2)
        elapsedMs += 120_000
        mainAnswers(late, code(fresh))
        receiver.connectError = TransferException(TransferFailure.Unreachable)

        fetch(byPerson = true)

        assertEquals(fresh, receiver.scanned)
        verify(requests, times(2)).askForHistory(any(), any())
    }

    @Test
    fun `an answer that is older than its code asks for another at the next try`() = runTest {
        val old = qrText(1)
        pass(24 * 60 * 60)
        mainAnswers(code(old))
        assertEquals(Outcome.NotOnNetwork, fetch())

        fetch()

        verify(requests, times(2)).askForHistory(any(), any())
    }

    @Test
    fun `the app lock waits for a transfer and not for an answer, and a try that is cancelled closes the connection`() = runTest {
        mainIsAsked()
        val answer = CompletableDeferred<RootRequests.Reply>()
        whenever(requests.historyAnswer(any())).doSuspendableAnswer { answer.await() }
        val run = launch { fetch() }
        runCurrent()
        assertFalse(useCase.underway)

        answer.complete(code(qrText(1)))
        runCurrent()
        assertTrue(useCase.underway)
        assertFalse(receiver.cancelled)

        run.cancelAndJoin()
        assertFalse(useCase.underway)
        assertTrue(receiver.cancelled)
        assertFalse(arrival.arrived)
    }

    @Test
    fun `an ask that lies here goes when the person wants the history now, once and with no second ask`() = runTest {
        mainIsAsked()
        whenever(requests.historyAnswer(any())).doSuspendableAnswer { awaitCancellation() }
        val run = launch { fetch() }
        runCurrent()
        verify(requests).askForHistory(eq(false), any())
        verify(requests, never()).hurryHistory()

        useCase.askNow()
        verify(requests).hurryHistory()
        run.cancelAndJoin()

        doReturn(RootRequests.Reply.TimedOut).whenever(requests).historyAnswer(any())
        fetch(byPerson = true)
        verify(requests, times(2)).hurryHistory()
        verify(requests, times(1)).askForHistory(any(), any())
    }

    @Test
    fun `a device on no local network asks for nothing and dials nothing, for a person either`() = runTest {
        sessions.localNetwork = false
        mainAnswers(code(qrText(1)))

        assertEquals(Outcome.NotOnNetwork, fetch())
        assertEquals(Outcome.NotOnNetwork, fetch(byPerson = true))
        useCase.askNow()

        verifyNoInteractions(requests)
        assertNull(receiver.scanned)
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
    fun `a main device that cannot be dialled is told apart from a system that lets no dial out, and its code is kept for both`() = runTest {
        for ((failure, outcome) in listOf(TransferFailure.Unreachable to Outcome.Unreachable, TransferFailure.Blocked to Outcome.Blocked)) {
            mainAnswers(code(qrText(1)))
            receiver.connectError = TransferException(failure)

            assertEquals(outcome, fetch())
            assertEquals(outcome, fetch())

            assertTrue(receiver.cancelled)
            verify(requests, times(1)).historyAnswer(any())
            pass(120)
            clearInvocations(requests)
        }
    }

    @Test
    fun `a code nobody listens under any more is dropped and another asked for at once, but not a third`() = runTest {
        val second = qrText(2)
        mainAnswers(code(qrText(1)), code(second))
        receiver.connectError = TransferException(TransferFailure.Refused)

        assertEquals(Outcome.Refused, fetch())

        verify(requests, times(2)).askForHistory(any(), any())
        assertEquals(second, receiver.scanned)
        clearInvocations(requests)
        fetch()
        verify(requests, times(2)).askForHistory(any(), any())
    }

    @Test
    fun `a code that comes too late to be dialled is kept for the next try`() = runTest {
        mainAnswers(code(qrText(1)))
        receiver.connectError = TransferException(TransferFailure.Unreachable)

        assertEquals(Outcome.MainAway, useCase(100, byPerson = true, mayDial = { false }))
        assertNull(receiver.scanned)

        assertEquals(Outcome.Unreachable, fetch())
        verify(requests, times(1)).askForHistory(any(), any())
    }

    @Test
    fun `a history that cannot be filed has not arrived, and a full disk is told apart`() = runTest {
        for ((failure, outcome) in listOf(BackupFailure.Corrupt to Outcome.Failed, BackupFailure.NoSpace to Outcome.NoSpace)) {
            mainAnswers(code(qrText(1)))
            whenever(archive.restoreHistory(any(), any(), any(), any())).thenReturn(BackupResult.Failed(failure))
            receiver.confirm()

            assertEquals(outcome, fetch())
        }

        assertFalse(arrival.arrived)
        assertTrue(receiver.cancelled)
        verify(archive, never()).createHistory(any(), any(), any())
    }
}
