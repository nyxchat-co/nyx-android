package com.nyx.nyxchat.ui.login

import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import com.nyx.nyxchat.utils.PlatformContext

/**
 * Asks for the phone's own PIN, pattern or password, never a fingerprint: only the credential makes
 * the system tell its Keystore again that the phone is unlocked (`LockSettingsService.unlockKeystore`).
 * [onAnswer] gets false when it was cancelled, or before Android 11, which has no such prompt. The result takes the prompt down.
 */
internal fun showPhoneUnlockPrompt(context: PlatformContext, title: String, onAnswer: (unlocked: Boolean) -> Unit): () -> Unit {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        onAnswer(false)
        return {}
    }
    val answer = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onAnswer(true)

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = onAnswer(false)
    }
    val cancellation = CancellationSignal()
    BiometricPrompt.Builder(context)
        .setTitle(title)
        .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        .build()
        .authenticate(cancellation, context.mainExecutor, answer)
    return cancellation::cancel
}
