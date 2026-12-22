package com.nyx.nyxchat.ui.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupOutput
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.CreateBackupUseCase
import com.nyx.nyxchat.domain.backup.RecoveryPhrase
import com.nyx.nyxchat.domain.backup.TestRecoveryWordlist
import com.nyx.nyxchat.domain.storage.FixedClock
import com.nyx.nyxchat.domain.storage.InMemoryStorageSettings
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.verify
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class CreateBackupViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val archive = TestBackupArchive()
    private val foreground = RecordingForeground()
    private val workHold = BackupWorkHold()
    private var stepUpKit = PinStepUpTestKit()
    private lateinit var viewModel: CreateBackupViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        run = BackupWriteRun(dagger.Lazy { CreateBackupUseCase(archive, InMemoryStorageSettings(), FixedClock(0)) }, foreground, workHold, CoroutineScope(SupervisorJob() + dispatcher))
        viewModel = newViewModel()
    }

    private lateinit var run: BackupWriteRun

    private fun newViewModel() = CreateBackupViewModel(run, TestRecoveryWordlist.wordlist, stepUpKit.pinStepUp)

    /** What the system does to the screen's view model when the app lock clears the back stack. */
    private fun clearScreen(model: CreateBackupViewModel) {
        val store = ViewModelStore()
        ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = model as T
            },
        )[CreateBackupViewModel::class.java]
        store.clear()
    }

    /** Continue is tapped and the PIN prompt it raises is answered right: the phrase is on screen. */
    private fun TestScope.startAndVerifyPin() {
        viewModel.onStartClicked()
        runCurrent()
        viewModel.stepUp.typePin()
        runCurrent()
    }

    private fun shownPhrase() = (viewModel.uiState.value.phase as CreateBackupPhase.Phrase).phrase

    /** The words the Confirm step asks for, typed untidily as a user would. */
    private fun typedAnswers(words: List<String>): List<CharArray> = (viewModel.uiState.value.phase as CreateBackupPhase.Confirm).positions.map { " ${words[it - 1].uppercase()} ".toCharArray() }

    /** The phrase is shown, saved and confirmed with the right words: the picker may open. */
    private fun TestScope.confirmPhrase(): RecoveryPhrase {
        startAndVerifyPin()
        val phrase = shownPhrase()
        viewModel.onPhraseSaved()
        viewModel.onConfirmClicked(typedAnswers(phrase.words), day)
        runCurrent()
        return phrase
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val day = LocalDate.of(2026, 11, 22)

    @Test
    fun `the right PIN shows a twelve-word phrase and opens no picker`() = runTest(dispatcher) {
        val events = mutableListOf<CreateBackupEvent>()
        val collector = launch { viewModel.events.toList(events) }

        viewModel.onStartClicked()
        runCurrent()

        assertNotNull("the PIN prompt is up", viewModel.stepUp.state.value)
        assertEquals(CreateBackupPhase.Form, viewModel.uiState.value.phase)
        viewModel.stepUp.typePin()
        runCurrent()
        assertNull(viewModel.stepUp.state.value)
        assertEquals(12, shownPhrase().words.size)
        assertTrue(events.isEmpty())
        collector.cancel()
    }

    @Test
    fun `a wrong PIN shows no phrase, counts through the PIN check, and a file chosen anyway writes nothing`() = runTest(dispatcher) {
        stepUpKit = PinStepUpTestKit(result = ValidatePinUseCase.Result.InvalidPin)
        viewModel = newViewModel()

        startAndVerifyPin()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        verify(stepUpKit.validatePin).invoke(ValidatePinUseCase.Params(PinStepUpTestKit.PIN))
        assertEquals(CreateBackupPhase.Form, viewModel.uiState.value.phase)
        assertEquals(0, archive.calls)
    }

    @Test
    fun `closing the PIN prompt shows no phrase and writes nothing`() = runTest(dispatcher) {
        viewModel.onStartClicked()
        runCurrent()

        viewModel.stepUp.dismiss()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        assertNull(viewModel.stepUp.state.value)
        assertEquals(CreateBackupPhase.Form, viewModel.uiState.value.phase)
        assertEquals(0, archive.calls)
    }

    @Test
    fun `saving the phrase asks for three distinct words in order`() = runTest(dispatcher) {
        startAndVerifyPin()

        viewModel.onPhraseSaved()

        val positions = (viewModel.uiState.value.phase as CreateBackupPhase.Confirm).positions
        assertEquals(3, positions.size)
        assertEquals(positions.distinct().sorted(), positions)
        assertTrue(positions.all { it in 1..12 })
    }

    @Test
    fun `a wrong word keeps the confirmation, opens no picker and writes nothing`() = runTest(dispatcher) {
        val events = mutableListOf<CreateBackupEvent>()
        val collector = launch { viewModel.events.toList(events) }
        startAndVerifyPin()
        val words = shownPhrase().words
        viewModel.onPhraseSaved()
        val positions = (viewModel.uiState.value.phase as CreateBackupPhase.Confirm).positions
        val typed = typedAnswers(words).toMutableList().also { it[1] = "no".toCharArray() }

        viewModel.onConfirmClicked(typed, day)
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        assertEquals(CreateBackupPhase.Confirm(positions, wrong = true), viewModel.uiState.value.phase)
        assertTrue(typed.all { word -> word.all { it == '\u0000' } })
        assertTrue(events.isEmpty())
        assertEquals(0, archive.calls)
        collector.cancel()
    }

    @Test
    fun `the right words, typed with capitals and padding, open the picker with a dated file name`() = runTest(dispatcher) {
        confirmPhrase()

        assertEquals(CreateBackupEvent.ChooseFile("nyx-backup-2026-11-22.nyxa"), viewModel.events.first())
    }

    @Test
    fun `a file chosen before the words are confirmed writes nothing`() = runTest(dispatcher) {
        startAndVerifyPin()

        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        assertEquals(0, archive.calls)
        assertTrue(viewModel.uiState.value.phase is CreateBackupPhase.Phrase)
    }

    @Test
    fun `the backup runs with the phrase and media on by default, then wipes the array and the phrase`() = runTest(dispatcher) {
        val phrase = confirmPhrase()
        val words = phrase.words
        assertTrue(viewModel.uiState.value.includeMedia)

        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        assertEquals(true, archive.includeMedia)
        assertEquals(words.joinToString(" "), archive.passphraseAtCall)
        assertTrue("the array the archive saw is wiped", archive.passphrase!!.all { it == '\u0000' })
        assertTrue(viewModel.uiState.value.phase is CreateBackupPhase.Done)
        assertTrue("the phrase is wiped once the backup is saved", phrase.words.isEmpty())
        assertEquals(listOf("start sending=true", "stop"), foreground.calls)
    }

    @Test
    fun `media can be switched off`() = runTest(dispatcher) {
        viewModel.onIncludeMediaChanged(false)
        confirmPhrase()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        assertEquals(false, archive.includeMedia)
    }

    @Test
    fun `a cancelled picker writes nothing and returns to the same phrase`() = runTest(dispatcher) {
        val phrase = confirmPhrase()
        viewModel.onFileChoiceCancelled()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        assertEquals(0, archive.calls)
        assertEquals(CreateBackupPhase.Phrase(phrase), viewModel.uiState.value.phase)
    }

    @Test
    fun `a file that cannot be opened ends in an io failure and still stops the foreground service`() = runTest(dispatcher) {
        confirmPhrase()
        viewModel.onFileChosen(BackupOutput { null })
        runCurrent()

        val phase = viewModel.uiState.value.phase
        assertTrue(phase is CreateBackupPhase.Failed && phase.failure is BackupFailure.Io)
        assertEquals("stop", foreground.calls.last())
    }

    @Test
    fun `a failed backup shows the failure and can be tried again with the same phrase`() = runTest(dispatcher) {
        archive.result = TestBackupArchive.failed(BackupFailure.Io())
        val phrase = confirmPhrase()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()
        assertTrue(viewModel.uiState.value.phase is CreateBackupPhase.Failed)

        viewModel.onTryAgain()

        assertEquals(CreateBackupPhase.Phrase(phrase), viewModel.uiState.value.phase)
        assertEquals(12, phrase.words.size)
    }

    private class DiscardingOutput : BackupOutput {
        var discarded = 0
        override fun open() = ByteArrayOutputStream()

        override fun discard() {
            discarded++
        }
    }

    @Test
    fun `a failed backup deletes the partial document`() = runTest(dispatcher) {
        archive.result = TestBackupArchive.failed(BackupFailure.Io())
        val output = DiscardingOutput()
        confirmPhrase()
        viewModel.onFileChosen(output)
        runCurrent()

        assertEquals(1, output.discarded)
    }

    @Test
    fun `a cancelled backup deletes the partial document`() = runTest(dispatcher) {
        archive.onCall = { kotlinx.coroutines.awaitCancellation() }
        val output = DiscardingOutput()
        val phrase = confirmPhrase()
        viewModel.onFileChosen(output)
        runCurrent()

        viewModel.onCancelClicked()
        runCurrent()

        assertEquals(1, output.discarded)
        assertEquals(CreateBackupPhase.Phrase(phrase), viewModel.uiState.value.phase)
    }

    @Test
    fun `a saved backup keeps its document`() = runTest(dispatcher) {
        val output = DiscardingOutput()
        confirmPhrase()
        viewModel.onFileChosen(output)
        runCurrent()

        assertEquals(0, output.discarded)
    }

    @Test
    fun `a phrase left alone does not hold the app lock and is wiped after five minutes, and the PIN is asked again`() = runTest(dispatcher) {
        startAndVerifyPin()
        val phrase = shownPhrase()
        assertFalse(workHold.isActive.value)

        advanceTimeBy(5.minutes - 1.milliseconds)
        runCurrent()
        assertTrue(viewModel.uiState.value.phase is CreateBackupPhase.Phrase)

        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(CreateBackupPhase.Form, viewModel.uiState.value.phase)
        assertTrue(phrase.words.isEmpty())
        val output = DiscardingOutput()
        viewModel.onFileChosen(output)
        runCurrent()
        assertEquals(0, archive.calls)
        assertEquals(1, output.discarded)
    }

    @Test
    fun `a backup that runs longer than the idle time is not cut short`() = runTest(dispatcher) {
        archive.onCall = { delay(10.minutes) }
        confirmPhrase()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })

        advanceTimeBy(10.minutes)
        runCurrent()

        assertTrue(viewModel.uiState.value.phase is CreateBackupPhase.Done)
    }

    @Test
    fun `the app lock is held off while the backup runs and released after`() = runTest(dispatcher) {
        var heldDuringRun = false
        archive.onCall = { heldDuringRun = workHold.isActive.value }
        confirmPhrase()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()

        assertTrue(heldDuringRun)
        assertFalse(workHold.isActive.value)
    }

    @Test
    fun `a backup under way outlives the screen the lock clears, and the next screen finds it done`() = runTest(dispatcher) {
        archive.onCall = { delay(10.minutes) }
        val output = DiscardingOutput()
        confirmPhrase()
        viewModel.onFileChosen(output)
        runCurrent()

        clearScreen(viewModel)
        advanceTimeBy(5.minutes)
        runCurrent()

        assertTrue("the write goes on", run.state.value is BackupWriteState.Working)
        assertTrue(workHold.isActive.value)
        val back = newViewModel()
        runCurrent()
        assertTrue(back.uiState.value.phase is CreateBackupPhase.Working)

        advanceTimeBy(5.minutes)
        runCurrent()

        assertTrue(back.uiState.value.phase is CreateBackupPhase.Done)
        assertEquals(0, output.discarded)
        assertFalse(workHold.isActive.value)
    }

    @Test
    fun `a finished backup the user never saw is shown by the next screen, then cleared`() = runTest(dispatcher) {
        confirmPhrase()
        viewModel.onFileChosen(BackupOutput { ByteArrayOutputStream() })
        runCurrent()
        clearScreen(viewModel)

        val back = newViewModel()
        runCurrent()
        assertTrue(back.uiState.value.phase is CreateBackupPhase.Done)

        back.onOutcomeShown()
        clearScreen(back)

        assertEquals(BackupWriteState.Idle, run.state.value)
    }
}
