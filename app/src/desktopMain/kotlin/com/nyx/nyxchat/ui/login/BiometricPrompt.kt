package com.nyx.nyxchat.ui.login

import com.nyx.nyxchat.utils.PlatformContext
import javax.crypto.Cipher

internal fun showBiometricPrompt(
    context: PlatformContext,
    cipher: Cipher,
    subtitle: String,
    onSucceeded: (Cipher?) -> Unit,
    onEnded: () -> Unit,
): (() -> Unit)? = null
