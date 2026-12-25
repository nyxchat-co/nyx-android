package com.nyx.nyxchat.ui.settings

import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.NoticeAction
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import javax.crypto.Cipher

// The biometric prompt and the system settings pages the settings list opens.

/**
 * The system biometric prompt bound to the hosting `FragmentActivity`, as a function that starts it for a
 * [Cipher]. Null when the host is not a `FragmentActivity` (previews, tests), in which case the caller reports a
 * failure rather than crashing.
 */
@Composable
internal fun rememberSettingsBiometric(
    onSucceeded: (Cipher?) -> Unit,
    onCancelled: () -> Unit,
    onFailed: () -> Unit,
): ((Cipher) -> Unit)? {
    val prompt = rememberSettingsBiometricPrompt(onSucceeded, onCancelled, onFailed) ?: return null
    val title = stringResource(R.string.biometrics_prompt_title)
    val subtitle = stringResource(R.string.biometrics_prompt_subtitle)
    val cancel = stringResource(R.string.biometrics_prompt_cancel)
    // Keyed on the strings so it survives recomposition but still rebuilds after a locale change.
    val info = remember(title, subtitle, cancel) {
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(cancel)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
    }
    return { cipher -> prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) }
}

/**
 * Builds the `BiometricPrompt` bound to the hosting `FragmentActivity`.
 *
 * Returns null when the host is not a `FragmentActivity` (previews, tests), in which case the
 * caller reports a failure rather than crashing.
 */
@Composable
private fun rememberSettingsBiometricPrompt(
    onSucceeded: (Cipher?) -> Unit,
    onCancelled: () -> Unit,
    onFailed: () -> Unit,
): BiometricPrompt? {
    val context = LocalContext.current
    val activity = context.findFragmentActivity()
    val executor = ContextCompat.getMainExecutor(context)

    return remember(activity) {
        activity?.let {
            try {
                BiometricPrompt(
                    it,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            super.onAuthenticationSucceeded(result)
                            onSucceeded(result.cryptoObject?.cipher)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            super.onAuthenticationError(errorCode, errString)
                            // Backing out is not a failure: leave the stored preference as it
                            // was and say nothing.
                            if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                                errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                            ) {
                                onCancelled()
                            } else {
                                onFailed()
                            }
                        }

                        override fun onAuthenticationFailed() {
                            super.onAuthenticationFailed()
                            onFailed()
                        }
                    },
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

private fun Context.findFragmentActivity(): FragmentActivity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        current = current.baseContext
    }
    return null
}

/**
 * Sends the user to the system screen where biometrics are enrolled.
 *
 * @return false when neither the enrolment intent nor the security-settings fallback resolved,
 *   so the caller can say so instead of leaving the user waiting for a screen that never opens.
 */
internal fun Context.openBiometricEnrollment(): Boolean {
    val enrollIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
            putExtra(
                Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                BiometricManager.Authenticators.BIOMETRIC_STRONG,
            )
        }
    } else {
        Intent(Settings.ACTION_SECURITY_SETTINGS)
    }
    return runCatching { startActivity(enrollIntent) }
        .recoverCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        .isSuccess
}

/**
 * Sends the user to Android's security settings, where a screen lock is set.
 *
 * @return false when no activity handles it.
 */
internal fun Context.openSecuritySettings(): Boolean = runCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }.isSuccess

/**
 * Sends the user to Android's notification settings for Nyx (API 26+), or to the app's details
 * screen where a device has no such screen.
 *
 * @return false when neither resolved.
 */
internal fun Context.openNotificationSettings(): Boolean {
    val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    return runCatching { startActivity(notificationSettings) }
        .recoverCatching { startActivity(appDetailsSettings()) }
        .isSuccess
}

/**
 * Sends the user to Android's screen that lets Nyx show calls on the full screen (API 34+), or to
 * the app's details screen where a device has no such screen.
 *
 * @return false when neither resolved.
 */
internal fun Context.openFullScreenIntentSettings(): Boolean {
    val fullScreenSettings = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", packageName, null))
    } else {
        appDetailsSettings()
    }
    return runCatching { startActivity(fullScreenSettings) }
        .recoverCatching { startActivity(appDetailsSettings()) }
        .isSuccess
}

/**
 * Sends the user to Android's "Display over other apps" screen for Nyx, the permission that lets a ring open the
 * call screen over the lock screen where the system drops its full-screen intent.
 *
 * @return false when no activity handles it.
 */
internal fun Context.openOverlaySettings(): Boolean = runCatching {
    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
}.isSuccess

/**
 * Opens the phone's main Settings, where a ColorOS phone keeps the "Auto launch" switch that no public screen reaches.
 *
 * @return false when no activity handles it.
 */
internal fun Context.openPhoneSettings(): Boolean = runCatching {
    startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

/**
 * The notice that a call can ring only as a heads-up, with the way to [openFullScreenIntentSettings];
 * null while full-screen intents are allowed, and always below API 34, where nothing withholds them.
 */
internal fun Context.fullScreenIntentNotice(): NyxNotice? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
    if (getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() != false) return null
    return NyxNotice(
        NoticeTone.Info,
        NoticeText(R.string.call_fsi_denied),
        action = NoticeAction(R.string.call_fsi_open_settings) { openFullScreenIntentSettings() },
    )
}

private fun Context.appDetailsSettings(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
