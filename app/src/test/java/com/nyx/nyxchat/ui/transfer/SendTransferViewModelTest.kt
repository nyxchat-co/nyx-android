package com.nyx.nyxchat.ui.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.transfer.DeviceWipeImpl
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.SendTransferArchiveUseCase
import com.nyx.nyxchat.domain.qr.QrMatrix
import com.nyx.nyxchat.domain.qr.RenderQrCodeUseCase
import com.nyx.nyxchat.domain.transfer.RetireDeviceUseCase
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.usecase.CloseOpenWhistlesUseCase
import com.nyx.nyxchat.ui.backup.TestBackupArchive
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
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
import java.util.BitSet
import kotlin.coroutines.cancellation.CancellationException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SendTransferViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val sender = FakeSender()
    private val archive = TestBackupArchive()
    private val closeWhistles: CloseOpenWhistlesUseCase = mock()
    private val retire: RetireDeviceUseCase = mock()
    private val renderQr: RenderQrCodeUseCase = mock()
    private val socket = FakeSocketHold()
    private val workHold = BackupWorkHold()
    private var stepUpKit = PinStepUpTestKit()
    private val order = mutableListOf<String>()
    private val appScope = CoroutineScope(SupervisorJob() + dispatcher)
    private lateinit var run: SendTransferRun
    private lateinit var viewModel: SendTransferViewModel

    @Before
    fun setUp() = runTest(dispatcher) {
        Dispatchers.setMain(dispatcher)
        whenever(renderQr(any(), any())).thenReturn(QrMatrix(1, BitSet()))
        run = newRun()
        viewModel = SendTransferViewModel(run, stepUpKit.pinStepUp)
    }

    private fun newRun() = SendTransferRun(dagger.Lazy { FakeSessions(sender) }, dagger.Lazy { SendTransferArchiveUseCase(archive) }, dagger.Lazy { closeWhistles }, dagger.Lazy { retire }, renderQr, socket, workHold, appScope, dispatcher)

    /** What the system does to the screen's view model when the app lock clears the back stack. */
    private fun clearScreen(vararg models: SendTransferViewModel) {
        val store = ViewModelStore()
        models.forEachIndexed { i, vm ->
            ViewModelProvider(
                store,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = vm as T
                },
            )["m$i", SendTransferViewModel::class.java]
        }
        store.clear()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val phase get() = viewModel.uiState.value.phase

    /** Start is tapped and the PIN prompt it raises is answered right, so the transfer begins. */
    private fun startVerified() {
        viewModel.onStartClicked()
        dispatcher.scheduler.runCurrent()
        viewModel.stepUp.typePin()
        dispatcher.scheduler.runCurrent()
    }

    @Test
    fun `start asks for the PIN again and begins nothing until it is right`() = runTest(dispatcher) {
        viewModel.onStartClicked()
        runCurrent()

        assertTrue("the PIN prompt is up", viewModel.stepUp.state.value != null)
        assertTrue(phase is SendTransferPhase.Explainer)
        assertEquals(0, sender.openCalls)
    }

    @Test
    fun `a wrong PIN leaves the transfer unstarted and counts through the PIN check`() = runTest(dispatcher) {
        stepUpKit = PinStepUpTestKit(result = ValidatePinUseCase.Result.InvalidPin)
        viewModel = SendTransferViewModel(newRun(), stepUpKit.pinStepUp)

        viewModel.onStartClicked()
        runCurrent()
        viewModel.stepUp.typePin()
        runCurrent()

        verify(stepUpKit.validatePin).invoke(ValidatePinUseCase.Params(PinStepUpTestKit.PIN))
        assertTrue(phase is SendTransferPhase.Explainer)
        assertEquals(0, sender.openCalls)
    }

    @Test
    fun `closing the PIN prompt starts nothing`() = runTest(dispatcher) {
        viewModel.onStartClicked()
        runCurrent()
        viewModel.stepUp.dismiss()
        runCurrent()

        assertTrue(phase is SendTransferPhase.Explainer)
        assertEquals(0, sender.openCalls)
    }

    @Test
    fun `starting shows the QR with the countdown and then asks for the digits once paired`() = runTest(dispatcher) {
        startVerified()
        runCurrent()

        val qr = phase as SendTransferPhase.ShowingQr
        assertEquals(120, qr.secondsLeft)
        advanceTimeBy(3_500)
        assertEquals(117, (phase as SendTransferPhase.ShowingQr).secondsLeft)

        sender.pair()
        runCurrent()
        assertTrue(phase is SendTransferPhase.EnterDigits)
    }

    @Test
    fun `no network ends in a failure that names it and leaves the phone alone`() = runTest(dispatcher) {
        sender.openError = TransferException(TransferFailure.NoNetwork)

        startVerified()
        runCurrent()

        assertEquals(SendFailure.Transfer(TransferFailure.NoNetwork), (phase as SendTransferPhase.Failed).failure)
        verify(retire, never()).invoke()
    }

    @Test
    fun `a wrong digit entry counts, and the third one fails the session without erasing`() = runTest(dispatcher) {
        startVerified()
        runCurrent()
        sender.pair()
        runCurrent()

        viewModel.onDigitsEntered("000000")
        assertEquals(1, (phase as SendTransferPhase.EnterDigits).wrongEntries)
        viewModel.onDigitsEntered("111111")
        viewModel.onDigitsEntered("222222")
        sender.failWith(TransferFailure.SasRejected)
        runCurrent()

        assertEquals(SendFailure.Transfer(TransferFailure.SasRejected), (phase as SendTransferPhase.Failed).failure)
        verify(retire, never()).invoke()
        verify(closeWhistles, never()).invoke(any())
    }

    private suspend fun kotlinx.coroutines.test.TestScope.reachSending() {
        startVerified()
        runCurrent()
        sender.pair()
        runCurrent()
        viewModel.onDigitsEntered("123456")
        runCurrent()
    }

    @Test
    fun `a failure while the whistles close holds the socket down never`() = runTest(dispatcher) {
        // Closing the whistles waits for the test, and ends normally once the job is stopped, rather than throwing
        val closing = CompletableDeferred<Unit>()
        whenever(closeWhistles.invoke(any())).doSuspendableAnswer {
            try {
                closing.await()
            } catch (_: CancellationException) {
                // returns all the same
            }
            0
        }
        reachSending()
        assertTrue(phase is SendTransferPhase.ClosingWhistles)

        sender.failWith(TransferFailure.PeerClosed)
        runCurrent()
        assertTrue(phase is SendTransferPhase.Failed)
        closing.complete(Unit)
        advanceUntilIdle()

        assertEquals("the socket was never held: ${socket.events}", emptyList<String>(), socket.events)
        assertFalse(socket.isDown)
        assertTrue(phase is SendTransferPhase.Failed)
    }

    @Test
    fun `whistles close first, then the socket goes down for the whole stream, then the phone is erased only after the acknowledgement`() = runTest(dispatcher) {
        whenever(closeWhistles.invoke(any())).doSuspendableAnswer {
            order += "whistles"
            0
        }
        whenever(retire.invoke()).doSuspendableAnswer { order += "retire" }
        archive.onCall = {
            order += "archive"
            assertTrue("the socket is down while the archive streams", socket.isDown)
        }

        reachSending()
        // The archive is written, the new phone has not answered: the phone is not erased yet.
        assertTrue(phase is SendTransferPhase.WaitingForNewPhone)
        assertEquals(listOf("whistles", "archive"), order)
        assertEquals(listOf("down"), socket.events)
        verify(retire, never()).invoke()

        sender.imported.complete(true)
        advanceUntilIdle()

        assertEquals(listOf("whistles", "archive", "retire"), order)
        assertEquals("the socket is never brought back on a phone that is erased", listOf("down"), socket.events)
        assertEquals(SendTransferPhase.Done, phase)
        assertTrue("the session key is wiped", sender.key.all { it == 0.toByte() })
        assertEquals(true, archive.sessionKey?.all { it == 0.toByte() })
    }

    @Test
    fun `no acknowledgement reconnects the socket and leaves the phone in service`() = runTest(dispatcher) {
        reachSending()

        sender.imported.complete(false)
        advanceUntilIdle()

        assertEquals(SendFailure.NoAcknowledgement, (phase as SendTransferPhase.Failed).failure)
        verify(retire, never()).invoke()
        assertEquals(listOf("down", "reconnect"), socket.events)
        assertTrue(sender.cancelled)
        assertFalse(workHold.isActive.value)
    }

    @Test
    fun `a failed archive reconnects the socket and leaves the phone in service`() = runTest(dispatcher) {
        archive.result = TestBackupArchive.failed(BackupFailure.Io())
        reachSending()
        advanceUntilIdle()

        assertEquals(SendFailure.Archive, (phase as SendTransferPhase.Failed).failure)
        verify(retire, never()).invoke()
        assertEquals(listOf("down", "reconnect"), socket.events)
    }

    @Test
    fun `the socket is untouched when the transfer fails before the digits matched`() = runTest(dispatcher) {
        startVerified()
        runCurrent()
        sender.pair()
        runCurrent()
        sender.failWith(TransferFailure.PeerClosed)
        runCurrent()

        assertTrue(phase is SendTransferPhase.Failed)
        assertEquals(emptyList<String>(), socket.events)
        verify(closeWhistles, never()).invoke(any())
    }

    @Test
    fun `the app lock is held off from the start of the session until it ends`() = runTest(dispatcher) {
        startVerified()
        runCurrent()
        assertTrue(workHold.isActive.value)

        viewModel.onCancelClicked()

        assertFalse(workHold.isActive.value)
    }

    @Test
    fun `the peer leaving mid transfer fails it without erasing`() = runTest(dispatcher) {
        archive.onCall = { sender.failWith(TransferFailure.PeerClosed) }
        startVerified()
        runCurrent()
        sender.pair()
        runCurrent()
        viewModel.onDigitsEntered("123456")
        advanceUntilIdle()

        assertTrue(phase is SendTransferPhase.Failed)
        verify(retire, never()).invoke()
        assertEquals(listOf("down", "reconnect"), socket.events)
    }

    @Test
    fun `cancelling before the digits returns to the explainer and ends the session`() = runTest(dispatcher) {
        startVerified()
        runCurrent()

        viewModel.onCancelClicked()

        assertEquals(SendTransferPhase.Explainer, phase)
        assertTrue(sender.cancelled)
        verify(retire, never()).invoke()
    }

    @Test
    fun `a failed erase after the acknowledgement offers a retry of the erase only`() = runTest(dispatcher) {
        var attempts = 0
        whenever(retire.invoke()).doSuspendableAnswer {
            attempts++
            if (attempts == 1) throw IllegalStateException("disk")
        }
        startVerified()
        runCurrent()
        sender.pair()
        runCurrent()
        viewModel.onDigitsEntered("123456")
        runCurrent()
        sender.imported.complete(true)
        advanceUntilIdle()
        assertEquals(SendFailure.RetireFailed, (phase as SendTransferPhase.Failed).failure)

        viewModel.onRetryErase()
        advanceUntilIdle()

        assertEquals(SendTransferPhase.Done, phase)
        verify(closeWhistles, times(1)).invoke(any())
        assertEquals(listOf("down"), socket.events)
        assertFalse(sender.rejected)
    }

    @Test
    fun `a transfer under way outlives the screen the lock clears and the next screen finds it`() = runTest(dispatcher) {
        reachSending()
        assertTrue(phase is SendTransferPhase.WaitingForNewPhone)

        clearScreen(viewModel)

        assertFalse("the sender is not cancelled", sender.cancelled)
        assertTrue(workHold.isActive.value)
        assertTrue(run.hasStateToShow)
        val back = SendTransferViewModel(run, stepUpKit.pinStepUp)
        assertTrue(back.uiState.value.phase is SendTransferPhase.WaitingForNewPhone)

        sender.imported.complete(true)
        advanceUntilIdle()

        verify(retire).invoke()
        assertEquals(SendTransferPhase.Done, back.uiState.value.phase)
    }

    @Test
    fun `a failure the screen never showed is kept for the next one, and one it showed is cleared`() = runTest(dispatcher) {
        reachSending()
        clearScreen(viewModel)
        sender.imported.complete(false)
        advanceUntilIdle()
        val unseen = SendTransferViewModel(run, stepUpKit.pinStepUp)
        assertEquals(SendFailure.NoAcknowledgement, (unseen.uiState.value.phase as SendTransferPhase.Failed).failure)

        unseen.onOutcomeShown()
        clearScreen(unseen)

        assertEquals(SendTransferPhase.Explainer, run.state.value.phase)
        assertFalse(run.hasStateToShow)
    }

    @Test
    fun `a wipe during a transfer cancels it first and the wipe still completes`() = runTest(dispatcher) {
        reachSending()
        assertTrue(phase is SendTransferPhase.WaitingForNewPhone)
        val steps = mutableListOf<String>()
        val wipe = DeviceWipeImpl(
            closeStores = { steps += "close" },
            directories = { emptyList() },
            eraseKeystore = { steps += "keystore" },
            ioDispatcher = Dispatchers.Unconfined,
            stopWork = {
                workHold.stopAll()
                steps += "stopped"
            },
        )

        wipe.wipe()

        assertEquals(listOf("stopped", "close", "keystore"), steps)
        assertTrue(sender.cancelled)
        assertFalse(workHold.isActive.value)
        verify(retire, never()).invoke()
    }
}
