package com.nyx.nyxchat.ui.backup

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupInput
import com.nyx.nyxchat.domain.backup.PhraseProblem
import com.nyx.nyxchat.domain.backup.RestoreBackupUseCase
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.backup.RestoreNotice
import com.nyx.nyxchat.domain.backup.TestRecoveryWordlist
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.security.usecase.HasSecureLockScreenUseCase
import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import java.io.ByteArrayInputStream

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreFileViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val archive = TestBackupArchive()
    private val authState: AuthenticationStateManager = mock()
    private val flow = RestoreFlowStore()
    private val foreground = RecordingForeground()
    private lateinit var viewModel: RestoreFileViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        flow.choose(RestoreMode.FromFile)
        viewModel = RestoreFileViewModel(RestoreBackupUseCase(archive), authState, flow, foreground, TestRecoveryWordlist.wordlist, lockScreen(secure = true), dagger.Lazy { PaywallGate.Open })
        viewModel.onFileChosen(BackupInput { ByteArrayInputStream(ByteArray(4)) })
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun lockScreen(secure: Boolean): HasSecureLockScreenUseCase = mock {
        on { invoke() } doReturn secure
    }

    @Test
    fun `should warn when the phone has no screen lock`() {
        val vm = RestoreFileViewModel(RestoreBackupUseCase(archive), authState, flow, foreground, TestRecoveryWordlist.wordlist, lockScreen(secure = false), dagger.Lazy { PaywallGate.Open })

        assertTrue(vm.uiState.value.showNoScreenLockWarning)
    }

    @Test
    fun `should not warn when the phone has a screen lock`() {
        assertFalse(viewModel.uiState.value.showNoScreenLockWarning)
    }

    private fun restoreWith(typed: String = PHRASE) {
        viewModel.onRestoreClicked(typed.toCharArray())
    }

    @Test
    fun `a wrong passphrase stays on the screen so another can be tried`() = runTest(dispatcher) {
        archive.result = TestBackupArchive.failed(BackupFailure.WrongPassphrase)

        restoreWith()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.phase is RestoreFilePhase.Passphrase)
        assertTrue(state.wrongPassphrase)
        assertNull(flow.notice.value)
        verify(authState, never()).onSetupCompleted()
    }

    @Test
    fun `each other failure ends the flow and leaves its own notice for Welcome`() = runTest(dispatcher) {
        val failures = listOf(BackupFailure.Corrupt, BackupFailure.NewerSchema, BackupFailure.NotFreshInstall, BackupFailure.NoSpace, BackupFailure.Io())
        for (failure in failures) {
            val store = RestoreFlowStore().also { it.choose(RestoreMode.FromFile) }
            val vm = RestoreFileViewModel(
                RestoreBackupUseCase(TestBackupArchive(TestBackupArchive.failed(failure))),
                authState,
                store,
                RecordingForeground(),
                TestRecoveryWordlist.wordlist,
                lockScreen(secure = true),
                dagger.Lazy { PaywallGate.Open },
            )
            vm.onFileChosen(BackupInput { ByteArrayInputStream(ByteArray(4)) })

            vm.onRestoreClicked(PHRASE.toCharArray())
            advanceUntilIdle()

            assertEquals(RestoreFileEvent.GoWelcome, vm.events.first())
            assertEquals(RestoreNotice.Backup(failure), store.notice.value)
            assertNull("the chosen mode is dropped", store.mode.value)
        }
    }

    @Test
    fun `a file that cannot be opened is an io failure`() = runTest(dispatcher) {
        viewModel.onFileChosen(BackupInput { null })

        restoreWith()
        advanceUntilIdle()

        assertEquals(RestoreFileEvent.GoWelcome, viewModel.events.first())
        assertTrue((flow.notice.value as RestoreNotice.Backup).failure is BackupFailure.Io)
    }

    @Test
    fun `success opens the session, clears the mode and goes home`() = runTest(dispatcher) {
        restoreWith()
        advanceUntilIdle()

        verify(authState).onSetupCompleted()
        assertEquals(RestoreFileEvent.GoOn(Destinations.HOME), viewModel.events.first())
        assertNull(flow.mode.value)
        assertNull(flow.notice.value)
    }

    @Test
    fun `the passphrase array is wiped once the restore ends`() = runTest(dispatcher) {
        restoreWith()
        advanceUntilIdle()

        assertTrue(archive.passphrase!!.all { it == '\u0000' })
    }

    @Test
    fun `a phrase that is not valid is refused before the file is opened and the key is derived`() = runTest(dispatcher) {
        val refused = mapOf(
            "" to PhraseProblem.WordCount,
            "legal winner thank" to PhraseProblem.WordCount,
            PHRASE.replace("yellow", "yelow") to PhraseProblem.UnknownWord(12),
            "abandon ".repeat(12) to PhraseProblem.Checksum,
        )
        for ((typed, problem) in refused) {
            val input = typed.toCharArray()

            assertFalse(viewModel.onRestoreClicked(input))

            assertEquals(problem, viewModel.uiState.value.problem)
            assertTrue("the typed array is wiped", input.all { it == '\u0000' })
        }
        advanceUntilIdle()
        assertEquals(0, archive.calls)
        assertTrue(foreground.calls.isEmpty())
    }

    @Test
    fun `a phrase typed untidily reaches the archive as the canonical words`() = runTest(dispatcher) {
        restoreWith("  LEGAL winner\tthank year wave sausage worth useful legal winner thank\nYellow ")
        advanceUntilIdle()

        assertEquals(PHRASE, archive.passphraseAtCall)
    }

    @Test
    fun `leaving the screen clears the mode and goes to Welcome`() = runTest(dispatcher) {
        viewModel.onCancelClicked()

        assertEquals(RestoreFileEvent.GoWelcome, viewModel.events.first())
        assertNull(flow.mode.value)
    }

    @Test
    fun `the restore runs under the foreground service and stops it after, on success and on failure`() = runTest(dispatcher) {
        restoreWith()
        advanceUntilIdle()
        assertEquals(listOf("start sending=false", "stop"), foreground.calls)

        val failingForeground = RecordingForeground()
        val vm = RestoreFileViewModel(
            RestoreBackupUseCase(TestBackupArchive(TestBackupArchive.failed(BackupFailure.Corrupt))),
            authState,
            RestoreFlowStore(),
            failingForeground,
            TestRecoveryWordlist.wordlist,
            lockScreen(secure = true),
            dagger.Lazy { PaywallGate.Open },
        )
        vm.onFileChosen(BackupInput { ByteArrayInputStream(ByteArray(4)) })
        vm.onRestoreClicked(PHRASE.toCharArray())
        advanceUntilIdle()
        assertEquals(listOf("start sending=false", "stop"), failingForeground.calls)
    }

    private companion object {
        const val PHRASE = "legal winner thank year wave sausage worth useful legal winner thank yellow"
    }
}
