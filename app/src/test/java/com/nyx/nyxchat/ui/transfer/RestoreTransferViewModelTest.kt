package com.nyx.nyxchat.ui.transfer

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreFromTransferUseCase
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.backup.RestoreNotice
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferReceiver
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.TransferState
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.TestBackupArchive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreTransferViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val receiver = FakeReceiver()
    private val archive = TestBackupArchive()
    private val authState: AuthenticationStateManager = mock()
    private val flow = RestoreFlowStore()
    private lateinit var viewModel: RestoreTransferViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        flow.choose(RestoreMode.FromTransfer)
        viewModel = RestoreTransferViewModel(FakeSessions(receiver = receiver), RestoreFromTransferUseCase(archive), authState, flow, lockScreen(secure = true), dagger.Lazy { PaywallGate.Open })
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun lockScreen(secure: Boolean): HasSecureLockScreenUseCase = mock {
        on { invoke() } doReturn secure
    }

    @Test
    fun `should warn when the phone has no screen lock, in every phase`() = runTest(dispatcher) {
        val vm = RestoreTransferViewModel(FakeSessions(receiver = receiver), RestoreFromTransferUseCase(archive), authState, flow, lockScreen(secure = false), dagger.Lazy { PaywallGate.Open })
        assertTrue(vm.uiState.value.showNoScreenLockWarning)

        vm.onQrScanned("scanned-code")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.phase is RestoreTransferPhase.ShowingDigits)
        assertTrue(vm.uiState.value.showNoScreenLockWarning)
    }

    @Test
    fun `should not warn when the phone has a screen lock`() = runTest(dispatcher) {
        viewModel.onQrScanned("scanned-code")
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showNoScreenLockWarning)
    }

    private val phase get() = viewModel.uiState.value.phase

    @Test
    fun `the first scanned code connects and the six digits show for the old phone`() = runTest(dispatcher) {
        viewModel.onQrScanned("scanned-code")
        runCurrent()

        assertEquals("scanned-code", receiver.scanned)
        assertEquals("654321", (phase as RestoreTransferPhase.ShowingDigits).sas)
    }

    @Test
    fun `a second scan while one is under way is ignored`() = runTest(dispatcher) {
        viewModel.onQrScanned("first")
        viewModel.onQrScanned("second")
        runCurrent()

        assertEquals("first", receiver.scanned)
    }

    @Test
    fun `a confirmed pairing restores with the session key, then acknowledges and goes home`() = runTest(dispatcher) {
        viewModel.onQrScanned("code")
        runCurrent()
        receiver.confirm()
        advanceUntilIdle()

        // The archive was restored with the very bytes the channel carried (a copy, taken before the wipe).
        assertEquals(List(32) { 9.toByte() }, archive.sessionKeyAtCall)
        assertTrue("the key is wiped after use", receiver.key.all { it == 0.toByte() })
        verify(authState).onSetupCompleted()
        assertTrue(receiver.acknowledged)
        assertEquals(RestoreTransferEvent.GoOn(Destinations.HOME), viewModel.events.first())
        assertNull(flow.mode.value)
        assertNull(flow.notice.value)
    }

    @Test
    fun `a restore failure keeps the user on the screen with the failure and sends no acknowledgement`() = runTest(dispatcher) {
        archive.result = TestBackupArchive.failed(BackupFailure.Corrupt)
        viewModel.onQrScanned("code")
        runCurrent()
        receiver.confirm()
        advanceUntilIdle()

        assertEquals(RestoreTransferPhase.Scanning, phase)
        assertEquals(RestoreNotice.Backup(BackupFailure.Corrupt), viewModel.uiState.value.error)
        assertFalse(receiver.acknowledged)
        verify(authState, never()).onSetupCompleted()
    }

    @Test
    fun `an invalid transfer code keeps the user on the transfer screen with the error`() = runTest(dispatcher) {
        receiver.connectError = TransferException(TransferFailure.Unreachable)

        viewModel.onQrScanned("code")
        advanceUntilIdle()

        assertEquals(RestoreTransferPhase.Scanning, phase)
        assertEquals(RestoreNotice.Transfer(TransferFailure.Unreachable), viewModel.uiState.value.error)
        assertTrue(receiver.cancelled)
        assertEquals(RestoreMode.FromTransfer, flow.mode.value)

        receiver.connectError = null
        viewModel.onQrScanned("again")
        runCurrent()
        assertTrue(phase is RestoreTransferPhase.ShowingDigits)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `the old phone leaving after pairing returns to the scanner with the reason`() = runTest(dispatcher) {
        viewModel.onQrScanned("code")
        runCurrent()
        receiver.mutableState.value = TransferState.Failed(TransferFailure.SasRejected)
        advanceUntilIdle()

        assertEquals(RestoreTransferPhase.Scanning, phase)
        assertEquals(RestoreNotice.Transfer(TransferFailure.SasRejected), viewModel.uiState.value.error)
    }

    @Test
    fun `cancelling ends the session and leaves no notice`() = runTest(dispatcher) {
        viewModel.onQrScanned("code")
        runCurrent()

        viewModel.onCancelClicked()

        assertTrue(receiver.cancelled)
        assertEquals(RestoreTransferEvent.GoWelcome, viewModel.events.first())
        assertNull(flow.mode.value)
        assertNull(flow.notice.value)
    }

    @Test
    fun `the old phone is told before this phone opens its session`() = runTest(dispatcher) {
        org.mockito.kotlin.whenever(authState.onSetupCompleted()).thenAnswer { receiver.events += "session" }
        viewModel.onQrScanned("code")
        runCurrent()
        receiver.confirm()
        advanceUntilIdle()

        assertEquals(listOf("acknowledged", "session"), receiver.events)
    }

    @Test
    fun `an acknowledgement that cannot be sent is retried for a minute, then tells the user the old phone is not erased before this phone opens`() = runTest(dispatcher) {
        var attempts = 0
        val failing = object : TransferReceiver by receiver {
            override suspend fun sendImported() {
                attempts++
                throw TransferException(TransferFailure.PeerClosed)
            }
        }
        val vm = RestoreTransferViewModel(
            object : TransferSessions {
                override fun newSender(skipSas: Boolean) = error("not used")

                override fun newReceiver(skipSas: Boolean): TransferReceiver = failing

                override fun hasLocalNetwork() = true
            },
            RestoreFromTransferUseCase(archive),
            authState,
            flow,
            lockScreen(secure = true),
            dagger.Lazy { PaywallGate.Open },
        )
        vm.onQrScanned("code")
        runCurrent()
        receiver.confirm()
        advanceUntilIdle()

        assertEquals("one try every two seconds for a minute", 31, attempts)
        assertEquals(RestoreTransferPhase.OldPhoneNotTold, vm.uiState.value.phase)
        verify(authState, never()).onSetupCompleted()

        vm.onOldPhoneNoticeRead()
        advanceUntilIdle()

        verify(authState).onSetupCompleted()
        assertEquals(RestoreTransferEvent.GoOn(Destinations.HOME), vm.events.first())
    }
}
