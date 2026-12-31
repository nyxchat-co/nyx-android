package com.nyx.nyxchat.ui.login

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nyx.nyxchat.R
import com.nyx.nyxchat.utils.PlatformContext
import javax.crypto.Cipher

/**
 * Raises a `BiometricPrompt` whose `CryptoObject` wraps [cipher], which the prompt authorises.
 * A success hands back that cipher; an error or a cancel ends it with [onEnded]. A single
 * unrecognised fingerprint is not an end: the system prompt goes on until it succeeds or errors.
 * Returns what takes the prompt down again, or null when [context] cannot host one, with neither callback called.
 */
internal fun showBiometricPrompt(
    context: PlatformContext,
    cipher: Cipher,
    subtitle: String,
    onSucceeded: (Cipher?) -> Unit,
    onEnded: () -> Unit,
): (() -> Unit)? {
    // A window that has saved its state takes no prompt: the library drops the request and calls nobody back
    val activity = (context as? FragmentActivity)?.takeUnless { it.supportFragmentManager.isStateSaved } ?: return null
    val biometricManager = BiometricManager.from(activity)

    when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
        BiometricManager.BIOMETRIC_SUCCESS -> {
            val executor = ContextCompat.getMainExecutor(activity)

            val biometricPrompt =
                BiometricPrompt(
                    activity,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            super.onAuthenticationSucceeded(result)
                            onSucceeded(result.cryptoObject?.cipher)
                        }

                        override fun onAuthenticationError(
                            errorCode: Int,
                            errString: CharSequence,
                        ) {
                            super.onAuthenticationError(errorCode, errString)
                            onEnded()
                        }
                    },
                )

            val promptInfo =
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(activity.getString(R.string.biometrics_prompt_title))
                    .setSubtitle(subtitle)
                    .setNegativeButtonText(activity.getString(R.string.biometrics_prompt_cancel))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .build()

            try {
                biometricPrompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
            } catch (e: Exception) {
                onEnded()
            }
            return biometricPrompt::cancelAuthentication
        }
        else -> {
            onEnded()
        }
    }
    return {}
}
