package com.nyx.nyxchat.ui.error

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.biometric.BiometricPrompt
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.ui.validation.ValidationResult
import com.nyx.nyxchat.ui.validation.ValidationRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Tests for the global error banner mapping: every [AppError] lands on a localized key from
 * `ErrorMessages`, and the English domain message never reaches the screen.
 *
 * Plain JUnit reads real `R.string` ids here because `app/build.gradle.kts` sets
 * `isIncludeAndroidResources = true` and `isReturnDefaultValues = true` for unit tests.
 */
class ErrorMessageConverterTest {

    @Test
    fun `should map a network error to the no internet message`() {
        assertMessage(ErrorMessages.Network.NO_INTERNET, AppError.NetworkError())
    }

    @Test
    fun `should map authentication errors by what failed`() {
        assertMessage(ErrorMessages.Auth.PIN_INCORRECT_RETRY, AppError.AuthenticationError("Invalid PIN"))
        assertMessage(ErrorMessages.Auth.BIOMETRIC_FAILED, AppError.AuthenticationError("Biometric check failed"))
        assertMessage(ErrorMessages.Auth.AUTHENTICATION_FAILED, AppError.AuthenticationError("Session rejected"))
    }

    @Test
    fun `should map each biometric prompt code to its own message`() {
        assertMessage(ErrorMessages.Biometric.HARDWARE_UNAVAILABLE, biometric(BiometricPrompt.ERROR_HW_UNAVAILABLE))
        assertMessage(ErrorMessages.Biometric.NONE_ENROLLED, biometric(BiometricPrompt.ERROR_NO_BIOMETRICS))
        assertMessage(ErrorMessages.Biometric.CANCELLED, biometric(BiometricPrompt.ERROR_USER_CANCELED))
        assertMessage(ErrorMessages.Biometric.LOCKOUT, biometric(BiometricPrompt.ERROR_LOCKOUT))
        assertMessage(ErrorMessages.Biometric.LOCKOUT_PERMANENT, biometric(BiometricPrompt.ERROR_LOCKOUT_PERMANENT))
    }

    @Test
    fun `should fall back to error_biometric_error for an unknown biometric code`() {
        assertMessage(ErrorMessages.Auth.BIOMETRIC_ERROR, biometric(BiometricPrompt.ERROR_VENDOR))
        assertMessage(ErrorMessages.Auth.BIOMETRIC_ERROR, AppError.BiometricError("Sensor said no"))
    }

    @Test
    fun `should map a database error to the save failed message`() {
        assertMessage(ErrorMessages.Storage.SAVE_FAILED, AppError.DatabaseError())
    }

    @Test
    fun `should prefer the message ValidationRules chose and fill in its number`() {
        assertMessage(
            ErrorMessages.Auth.PIN_INVALID_LENGTH,
            ValidationRules.validatePin("12").error(),
            listOf(AppConstants.Security.PIN_LENGTH),
        )
        assertMessage(ErrorMessages.Auth.PIN_REQUIRED, ValidationRules.validatePin("").error())
        assertMessage(
            ErrorMessages.Validation.DISPLAY_NAME_TOO_SHORT,
            ValidationRules.validateDisplayName("a").error(),
            listOf(AppConstants.Validation.MIN_DISPLAY_NAME_LENGTH),
        )
        assertMessage(
            ErrorMessages.Validation.DISPLAY_NAME_TOO_LONG,
            ValidationRules.validateDisplayName("a".repeat(AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH + 1)).error(),
            listOf(AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH),
        )
        assertMessage(ErrorMessages.Validation.MESSAGE_EMPTY, ValidationRules.validateMessage("").error())
    }

    @Test
    fun `should map a validation error without a message id by its field`() {
        assertMessage(
            ErrorMessages.Auth.PIN_INVALID_LENGTH,
            AppError.ValidationError(field = "pin"),
            listOf(AppConstants.Security.PIN_LENGTH),
        )
        assertMessage(ErrorMessages.Validation.DISPLAY_NAME_REQUIRED, AppError.ValidationError(field = "displayName"))
    }

    @Test
    fun `should fall back to error_invalid_input for an unknown validation field`() {
        assertMessage(ErrorMessages.Validation.INVALID_INPUT, AppError.ValidationError("Conversation ID is required"))
        assertMessage(
            ErrorMessages.Validation.INVALID_INPUT,
            AppError.ValidationError("Organisation id has the wrong shape", field = "orgId"),
        )
    }

    @Test
    fun `should map crypto errors by the operation that failed`() {
        assertMessage(ErrorMessages.Crypto.IDENTIFIER_FAILED, AppError.CryptoError("Could not generate a whistle DID"))
        assertMessage(ErrorMessages.Messaging.ENCRYPT_FAILED, AppError.CryptoError("Message encryption failed: x"))
        assertMessage(ErrorMessages.Messaging.DECRYPT_FAILED, AppError.CryptoError("Message decryption failed: x"))
        assertMessage(ErrorMessages.Crypto.FAILED, AppError.CryptoError())
    }

    @Test
    fun `should map an unpack failure to the decrypt message`() {
        // The two keys must differ for this regression to mean anything
        assertNotEquals(ErrorMessages.Messaging.ENCRYPT_FAILED, ErrorMessages.Messaging.DECRYPT_FAILED)

        assertMessage(ErrorMessages.Messaging.DECRYPT_FAILED, AppError.MessageError("Failed to unpack message"))
        assertMessage(ErrorMessages.Messaging.ENCRYPT_FAILED, AppError.MessageError("Failed to pack message"))
    }

    @Test
    fun `should map the remaining message errors`() {
        assertMessage(ErrorMessages.Messaging.SEND_FAILED, AppError.MessageError("Could not send the reply"))
        assertMessage(ErrorMessages.Messaging.FAILED, AppError.MessageError("Could not open the whistle"))
    }

    @Test
    fun `should map camera errors by what failed`() {
        assertMessage(ErrorMessages.Camera.UNAVAILABLE, AppError.CameraError("No camera hardware"))
        assertMessage(ErrorMessages.Camera.PERMISSION_REQUIRED, AppError.CameraError("Permission denied"))
        assertMessage(ErrorMessages.Camera.INIT_FAILED, AppError.CameraError("Camera initialization failed"))
        assertMessage(ErrorMessages.Camera.DETECTION_FAILED, AppError.CameraError("Barcode detection failed"))
        assertMessage(ErrorMessages.Camera.GENERIC, AppError.CameraError())
    }

    @Test
    fun `should map the whistle directory errors to the whistles strings`() {
        assertMessage(ErrorMessages.Whistles.DIRECTORY_UNAVAILABLE, AppError.DirectoryUnavailable())
        assertMessage(ErrorMessages.Whistles.SIGNATURE_INVALID, AppError.DirectorySignatureInvalid())
        assertMessage(ErrorMessages.Whistles.DIRECTORY_EXPIRED, AppError.DirectoryExpired())
        assertMessage(ErrorMessages.Whistles.ENTRY_CHANGED, AppError.DirectoryEntryChanged())
        assertMessage(ErrorMessages.Whistles.ORGANIZATION_INACTIVE, AppError.OrganizationInactive())
    }

    @Test
    fun `should never surface a raw GeneralError message`() {
        assertMessage(ErrorMessages.General.OPERATION_FAILED, AppError.GeneralError("Internal state 0x2A"))
        assertMessage(ErrorMessages.General.OPERATION_FAILED, AppError.GeneralError(""))
    }

    @Test
    fun `should map an unknown error to the something went wrong message`() {
        assertMessage(ErrorMessages.General.SOMETHING_WENT_WRONG, AppError.UnknownError("boom"))
    }

    @Test
    fun `should keep an AppError as itself when converting a throwable`() {
        // Given the error PinSetupViewModel hands to handleError
        val validationError = ValidationRules.validatePin("").error()

        // When
        val converted = validationError.toAppError()

        // Then it keeps its type, so the banner names the real problem
        assertSame(validationError, converted)
        assertMessage(ErrorMessages.Auth.PIN_REQUIRED, converted)
    }

    @Test
    fun `should still flatten a plain exception to an unknown error`() {
        assertTrue(IllegalStateException("boom").toAppError() is AppError.UnknownError)
    }

    @Test
    fun `should map a frame refused as too large to the message too long text`() {
        // Given a frame the socket write refused for its size
        val converted = FrameTooLargeException(frameBytes = 786_433, limitBytes = 786_432).toAppError()

        // Then it says why, rather than "Something went wrong"
        assertTrue(converted is AppError.ValidationError)
        assertMessage(ErrorMessages.Validation.MESSAGE_TOO_LONG, converted)
    }

    private fun assertMessage(expectedResId: Int, error: AppError, expectedArgs: List<Any> = emptyList()) {
        assertEquals(BannerMessage.Resource(expectedResId, expectedArgs), error.toBannerMessage())
    }

    private fun biometric(code: Int) = AppError.BiometricError(errorCode = code)

    private fun ValidationResult.error(): AppError.ValidationError = (this as ValidationResult.Invalid).error
}

/**
 * Pins [BannerMessage.resolve] handing [BannerMessage.Resource.formatArgs] to `stringResource`, so
 * a `%d` key renders with its number filled in.
 *
 * `ui-test-junit4` sits on the instrumented classpath only, so this composes straight into a
 * Robolectric `ComponentActivity` (declared by the debug `ui-test-manifest`) and reads the resolved
 * String back out of the composition.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class BannerMessageResolveTest {

    @Test
    fun `should fill the format args into the resolved string`() {
        // Given a message whose key quotes the PIN length
        val message = BannerMessage.Resource(
            ErrorMessages.Auth.PIN_INVALID_LENGTH,
            listOf(AppConstants.Security.PIN_LENGTH),
        )

        // When it resolves inside a composition
        val resolved = resolveInComposition(message)

        // Then the English copy carries the number in place of %d
        assertEquals("PIN must be ${AppConstants.Security.PIN_LENGTH} digits", resolved)
    }

    private fun resolveInComposition(message: BannerMessage): String? {
        var resolved: String? = null
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent { resolved = message.resolve() }
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            controller.pause().stop().destroy()
        }
        return resolved
    }
}
