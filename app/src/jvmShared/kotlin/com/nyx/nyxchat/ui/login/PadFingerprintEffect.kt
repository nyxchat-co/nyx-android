package com.nyx.nyxchat.ui.login

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.nyx.nyxchat.R
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.rememberPlatformContext
import javax.crypto.Cipher

/**
 * Raises the system's fingerprint prompt that [ui] asks for, on a pad that is not the login screen's own, and hands its answer to
 * [login]. A pad that goes takes the prompt with it, and an answer that still comes unlocks nothing.
 */
@Composable
internal fun PadFingerprintEffect(
    ui: LogInUiState,
    login: LogInViewModel,
    show: (PlatformContext, Cipher, String, (Cipher?) -> Unit, () -> Unit) -> (() -> Unit)? = ::showBiometricPrompt,
) {
    val context = rememberPlatformContext()
    // The login keeps the request past the pad, and would show it again to the same one made anew
    DisposableEffect(login) { onDispose { login.onBiometricCancelled() } }
    val cipher = ui.biometricCipher.takeIf { ui.showBiometricPrompt }
    DisposableEffect(cipher) {
        var over = false
        var cancel: (() -> Unit)? = null
        if (cipher != null) {
            val subtitle = context.getString(if (ui.biometricRetry) R.string.biometrics_prompt_retry else R.string.biometrics_prompt_subtitle)
            val succeeded = { authorised: Cipher? ->
                if (!over) {
                    over = true
                    login.onBiometricSuccess(authorised)
                }
            }
            val ended = {
                if (!over) {
                    over = true
                    login.onBiometricCancelled()
                }
            }
            cancel = show(context, cipher, subtitle, succeeded, ended)
            if (cancel == null) ended()
        }
        onDispose {
            if (over) return@onDispose
            over = true
            cancel?.invoke()
        }
    }
}
