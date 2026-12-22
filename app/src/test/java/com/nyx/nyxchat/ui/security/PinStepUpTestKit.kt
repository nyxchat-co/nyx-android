package com.nyx.nyxchat.ui.security

import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/**
 * A real [PinStepUp] over a mocked [ValidatePinUseCase] that answers [result] to every PIN: what
 * the view models of the three gated actions are built with in their tests. [validatePin] is the one every attempt goes through, so a test can
 * count the PINs the prompt sent.
 */
class PinStepUpTestKit(
    result: ValidatePinUseCase.Result = ValidatePinUseCase.Result.Success,
) {
    val validatePin: ValidatePinUseCase = mock {
        onBlocking { invoke(any()) } doReturn result
    }
    val pinStepUp = PinStepUp(validatePin)

    companion object {
        const val PIN = "482915"
    }
}

/** Types [pin] on the prompt's keypad, digit by digit. */
fun PinStepUpPrompt.typePin(pin: String = PinStepUpTestKit.PIN) {
    pin.forEach { onDigitPressed(it.toString()) }
}
