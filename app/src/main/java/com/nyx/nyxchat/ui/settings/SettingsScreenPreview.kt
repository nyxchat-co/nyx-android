package com.nyx.nyxchat.ui.settings

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.domain.security.usecase.GetBiometricAvailabilityUseCase
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

/**
 * Previews for the Settings tab's render paths.
 *
 * All four states are covered: loading, error, and the two success shapes that differ enough to
 * be worth eyeballing (biometrics available vs. mid-rename). There is no genuine empty state —
 * see the note on [SettingsUiState.hasContent].
 *
 * The RTL and large-text previews target the loaded screen, which is where layout can actually
 * break: every row is a label/value pair that has to wrap without pushing the chevron off the
 * edge. The Privacy section adds its two conditional rows and its unavailable switch.
 */
private fun loadedState() = SettingsUiState(
    isLoading = false,
    displayName = "Mark Anderson",
    avatarUrl = null,
    biometricAvailability = GetBiometricAvailabilityUseCase.Result.AVAILABLE,
    isBiometricEnabled = true,
    lockTimeout = AppLockTimeout.FIVE_MINUTES,
    availableLanguages = listOf(
        Language(code = "en", displayName = "English", isSelected = true),
        Language(code = "sr", displayName = "Srpski"),
    ),
    currentLanguage = Language(code = "en", displayName = "English", isSelected = true),
)

@Composable
private fun PreviewContent(state: SettingsUiState) {
    MyApplicationTheme {
        SettingsContent(
            state = state,
            bottomContentPadding = Dimensions.bottomNavHeight,
            onEditDisplayName = {},
            onDisplayNameDraftChange = {},
            onDisplayNameSave = {},
            onDisplayNameCancel = {},
            onChangePicture = {},
            onRemovePicture = {},
            onChangePin = {},
            onDuressPin = {},
            onPresenceCheck = {},
            onSecretCode = {},
            onBiometricToggle = {},
            onLockTimeoutClick = {},
            onLinkPreviewToggle = {},
            onIncognitoKeyboardToggle = {},
            onScreenSecurityToggle = {},
            onDefaultChatTimerClick = {},
            onMediaQualityClick = {},
            onDoubleTapClick = {},
            onMessageTextSizeClick = {},
            onSetScreenLock = {},
            onAllowNotificationsClick = {},
            onAllowFullScreenIntentClick = {},
            onAllowLockScreenCallsClick = {},
            onLanguageClick = {},
            onCreateBackupClick = {},
            onTransferClick = {},
            onLinkedDevicesClick = {},
            onStorageClick = {},
            onPrivacyLevelClick = {},
            onTermsClick = {},
            onLicencesClick = {},
            onDeleteAccountClick = {},
        )
    }
}

@Preview(name = "Loaded — light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Loaded — dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentPreview() = PreviewContent(loadedState())

@Preview(name = "Loaded — RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentRtlPreview() = PreviewContent(loadedState())

@Preview(name = "Loaded — large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentLargeTextPreview() = PreviewContent(loadedState())

@Preview(name = "Editing name with error", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentEditingPreview() = PreviewContent(
    loadedState().copy(
        isEditingDisplayName = true,
        displayNameDraft = "",
        displayNameError = DisplayNameError.EMPTY,
    ),
)

@Preview(name = "No biometric hardware", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentNoBiometricsPreview() = PreviewContent(
    loadedState().copy(
        biometricAvailability = GetBiometricAvailabilityUseCase.Result.UNSUPPORTED,
        isBiometricEnabled = false,
    ),
)

@Preview(name = "No screen lock", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentNoScreenLockPreview() = PreviewContent(loadedState().copy(hasSecureLockScreen = false))

@Preview(name = "Notifications and full-screen calls not allowed", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Notifications not allowed — large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentNotificationsOffPreview() = PreviewContent(
    loadedState().copy(
        notificationsEnabled = false,
        showFullScreenIntentOffer = true,
    ),
)

@Preview(name = "No closed-app delivery", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "No closed-app delivery — RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsContentNoClosedAppDeliveryPreview() = PreviewContent(
    loadedState().copy(isClosedAppDeliveryMissing = true),
)

@Preview(name = "Loading", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsLoadingPreview() {
    MyApplicationTheme { SettingsLoading() }
}

@Preview(name = "Error", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Error — large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsErrorPreview() {
    MyApplicationTheme { SettingsError(onRetry = {}) }
}
