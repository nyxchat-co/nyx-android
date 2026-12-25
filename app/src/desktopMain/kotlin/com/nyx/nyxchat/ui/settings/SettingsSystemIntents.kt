package com.nyx.nyxchat.ui.settings

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.utils.PlatformContext
import javax.crypto.Cipher

@Composable
internal fun rememberSettingsBiometric(
    onSucceeded: (Cipher?) -> Unit,
    onCancelled: () -> Unit,
    onFailed: () -> Unit,
): ((Cipher) -> Unit)? = null

internal fun PlatformContext.openBiometricEnrollment(): Boolean = false

internal fun PlatformContext.openSecuritySettings(): Boolean = false

internal fun PlatformContext.openNotificationSettings(): Boolean = false

internal fun PlatformContext.openFullScreenIntentSettings(): Boolean = false

internal fun PlatformContext.openOverlaySettings(): Boolean = false

internal fun PlatformContext.openPhoneSettings(): Boolean = false

internal fun PlatformContext.fullScreenIntentNotice(): NyxNotice? = null
