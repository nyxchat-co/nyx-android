package com.nyx.nyxchat.ui.security

import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

/**
 * The PIN re-entry in front of the backup, the transfer and biometrics: the action runs once on a
 * right PIN and never otherwise, every attempt goes through the PIN check that counts it, and no
 * earlier unlock or step-up lets the next action skip the prompt.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PinStepUpPromptTest {

    private fun TestScope.prompt(kit: PinStepUpTestKit) = kit.pinStepUp.prompt(this)

    @Test
    fun `should show nothing until an action asks`() = runTest(StandardTestDispatcher()) {
        val prompt = prompt(PinStepUpTestKit())

        assertNull(prompt.state.value)
    }

    @Test
    fun `should run the action once, after a right PIN, and close`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit()
        val prompt = prompt(kit)
        var ran = 0

        prompt.require { ran++ }
        advanceUntilIdle()
        assertEquals("the action waits for the PIN", 0, ran)
        prompt.typePin()
        advanceUntilIdle()

        assertEquals(1, ran)
        assertNull(prompt.state.value)
        verify(kit.validatePin).invoke(ValidatePinUseCase.Params(PinStepUpTestKit.PIN))
    }

    @Test
    fun `should ask again for the next action, however fresh the last PIN is`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit()
        val prompt = prompt(kit)
        var ran = 0

        prompt.require { ran++ }
        advanceUntilIdle()
        prompt.typePin()
        advanceUntilIdle()
        prompt.require { ran++ }
        advanceUntilIdle()

        assertEquals("the second action did not skip the prompt", 1, ran)
        assertTrue(prompt.state.value != null)
        prompt.typePin()
        advanceUntilIdle()
        assertEquals(2, ran)
        verify(kit.validatePin, times(2)).invoke(ValidatePinUseCase.Params(PinStepUpTestKit.PIN))
    }

    @Test
    fun `should not run the action after a wrong PIN, clear the pad and name the error`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit(result = ValidatePinUseCase.Result.InvalidPin)
        val prompt = prompt(kit)
        var ran = 0

        prompt.require { ran++ }
        advanceUntilIdle()
        prompt.typePin()
        advanceUntilIdle()

        assertEquals(0, ran)
        val state = prompt.state.value!!
        assertEquals("", state.enteredPin)
        assertEquals(PinStepUpError.INCORRECT, state.error)
        assertFalse(state.isLoading)
    }

    @Test
    fun `should say a lockout is a lockout and run nothing`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit(result = ValidatePinUseCase.Result.LockedOut(remainingSeconds = 30))
        val prompt = prompt(kit)
        var ran = 0

        prompt.require { ran++ }
        advanceUntilIdle()
        prompt.typePin()
        advanceUntilIdle()

        assertEquals(0, ran)
        assertEquals(PinStepUpError.LOCKED_OUT, prompt.state.value!!.error)
    }

    @Test
    fun `should drop the action and tell the asker when the prompt is closed`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit()
        val prompt = prompt(kit)
        var ran = 0
        var dismissed = 0

        prompt.require(onDismissed = { dismissed++ }) { ran++ }
        advanceUntilIdle()
        prompt.dismiss()
        prompt.typePin()
        advanceUntilIdle()

        assertEquals(0, ran)
        assertEquals(1, dismissed)
        assertNull(prompt.state.value)
    }

    @Test
    fun `should keep the PIN out of the state's text`() = runTest(StandardTestDispatcher()) {
        val prompt = prompt(PinStepUpTestKit())

        prompt.require { }
        advanceUntilIdle()
        prompt.typePin("48291")

        assertFalse(prompt.state.value.toString().contains("48291"))
    }

    @Test
    fun `requirePin hands the checked PIN to the action, once`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit()
        val prompt = prompt(kit)
        val handed = mutableListOf<String>()

        prompt.requirePin { handed += it }
        advanceUntilIdle()
        assertTrue("nothing is handed before the PIN is right", handed.isEmpty())
        prompt.typePin()
        advanceUntilIdle()

        assertEquals(listOf(PinStepUpTestKit.PIN), handed)
        assertNull(prompt.state.value)
    }

    @Test
    fun `requirePin hands over nothing after a wrong PIN`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit(result = ValidatePinUseCase.Result.InvalidPin)
        val prompt = prompt(kit)
        val handed = mutableListOf<String>()

        prompt.requirePin { handed += it }
        advanceUntilIdle()
        prompt.typePin()
        advanceUntilIdle()

        assertTrue(handed.isEmpty())
    }

    @Test
    fun `requirePin drops the action and the PIN when the prompt is dismissed`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit()
        val prompt = prompt(kit)
        val handed = mutableListOf<String>()
        var dismissed = 0

        prompt.requirePin(onDismissed = { dismissed++ }) { handed += it }
        advanceUntilIdle()
        prompt.dismiss()
        prompt.typePin()
        advanceUntilIdle()

        assertTrue(handed.isEmpty())
        assertEquals(1, dismissed)
    }

    @Test
    fun `requirePin and require are one prompt, and the last asker wins`() = runTest(StandardTestDispatcher()) {
        val kit = PinStepUpTestKit()
        val prompt = prompt(kit)
        val handed = mutableListOf<String>()
        var ran = 0

        prompt.require { ran++ }
        prompt.requirePin { handed += it }
        advanceUntilIdle()
        prompt.typePin()
        advanceUntilIdle()

        assertEquals(0, ran)
        assertEquals(1, handed.size)
    }
}
