package com.nyx.nyxchat.ui.settings

import javax.crypto.Cipher

/**
 * One-shot things the Settings screen must do that the ViewModel cannot do itself.
 *
 * A `SharedFlow` of these rather than boolean flags on [SettingsUiState]: a flag replays to
 * every new collector, so a rotation mid-navigation fires the same navigation twice.
 */
sealed interface SettingsEvent {
    /** Open the change-PIN flow. */
    data object NavigateToChangePin : SettingsEvent

    /** Open the duress PIN screen. */
    data object NavigateToDuressPin : SettingsEvent

    data object NavigateToPresenceCheck : SettingsEvent

    /** Open the secret code screen. */
    data object NavigateToSecretCode : SettingsEvent

    /** Open the read-only Terms viewer. */
    data object NavigateToTerms : SettingsEvent

    /**
     * Raise the system `BiometricPrompt` over [cipher], the encrypt cipher the prompt's
     * `CryptoObject` wraps. Only a Composable holding a `FragmentActivity` can do this, so the
     * ViewModel asks and waits for the result, and the authorised cipher, to come back in.
     */
    class RequestBiometricAuthentication(val cipher: Cipher) : SettingsEvent

    /** Send the user to the system screen where biometrics are enrolled. */
    data object OpenBiometricEnrollmentSettings : SettingsEvent

    /** Open the system photo picker for the profile picture. */
    data object PickProfilePicture : SettingsEvent

    /** The picked photo could not be made into a profile picture. */
    data object ProfilePictureFailed : SettingsEvent

    /** The rename landed; the screen announces it for accessibility. */
    data object DisplayNameSaved : SettingsEvent

    /** Send the user to Android's notification settings for Nyx, where notifications are allowed. */
    data object OpenNotificationSettings : SettingsEvent

    /** Send the user to Android's security settings, where a screen lock is set. */
    data object OpenSecuritySettings : SettingsEvent

    /** Send the user to Android's screen that lets Nyx show calls on the full screen (API 34+). */
    data object OpenFullScreenIntentSettings : SettingsEvent

    data object OpenOverlaySettings : SettingsEvent

    data object OpenPhoneSettings : SettingsEvent
}
