package com.nyx.nyxchat.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.appearance.AppearanceSettingsRow
import com.nyx.nyxchat.ui.chat.components.ChatTimerSheet
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.components.openTermsPage
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.rememberImagePicker
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.DisplayNameModal
import com.nyx.nyxchat.ui.settings.components.DoubleTapModal
import com.nyx.nyxchat.ui.settings.components.LockTimeoutModal
import com.nyx.nyxchat.ui.settings.components.MediaQualityModal
import com.nyx.nyxchat.ui.settings.components.MessageTextSizeModal
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.welcome.components.LanguageSelectionModal
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * The Settings tab.
 *
 * Signature mirrors `ChatsScreen` / `WhistlesScreen` so `MainScreen` can drop it into the same
 * `when` branch: everything is defaulted, including [bottomContentPadding], which the tab
 * spends as scroll padding because the content deliberately draws behind the translucent
 * bottom bar rather than being inset by the Scaffold.
 */
@Composable
fun SettingsScreen(
    navigationHandler: NavigationHandler? = null,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
    modalHazeState: HazeState? = null,
    // The reminder row, the subscription and the diagnostics rows of About have a Hilt view model of their own, on the phone only; where there is none, or a test runs the screen without Hilt, the slot stays empty
    backupReminderRow: @Composable () -> Unit = {},
    // The same for the palette choice, which reads and writes through a Hilt view model of its own
    appearanceRow: @Composable () -> Unit = { AppearanceSettingsRow() },
    subscriptionSection: @Composable () -> Unit = {},
    diagnosticsRows: @Composable () -> Unit = {},
    // Height of the translucent bottom bar this content draws behind, supplied by MainScreen
    bottomContentPadding: Dp = Dimensions.bottomNavHeight,
    onModalStateChanged: ((Boolean) -> Unit)? = null,
    // Where Settings is not a tab, the way back to what it was opened from
    onBack: (() -> Unit)? = null,
    // Drawn in place of the phone's list, by a window that lays the settings out in pages
    page: (@Composable (SettingsUiState) -> Unit)? = null,
    // A [page] with something to show even when the profile could not be read
    pageStandsAlone: Boolean = false,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // The PIN asked again before biometrics are turned on
    PinStepUpHost(viewModel.stepUp)

    // Coming back from the system biometric-enrolment screen, or from Change PIN, can change
    // what this screen should say. RESUMED rather than a one-shot LaunchedEffect(Unit).
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.refreshSecurityState()
            // Notifications and full-screen calls are allowed in Android's own settings.
            viewModel.refreshNotificationAccess()
        }
    }

    LaunchedEffect(uiState.isAnyModalVisible) {
        onModalStateChanged?.invoke(uiState.isAnyModalVisible)
    }

    val authenticate = rememberSettingsBiometric(
        onSucceeded = viewModel::onBiometricAuthenticationSucceeded,
        onCancelled = viewModel::onBiometricAuthenticationCancelled,
        onFailed = viewModel::onBiometricAuthenticationFailed,
    )

    val pickPicture = rememberImagePicker(viewModel::onPictureChosen)

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                SettingsEvent.NavigateToChangePin ->
                    navigationHandler?.navigate(Destinations.CHANGE_PIN) { launchSingleTop = true }
                SettingsEvent.NavigateToDuressPin ->
                    navigationHandler?.navigate(Destinations.DURESS_PIN) { launchSingleTop = true }
                SettingsEvent.NavigateToPresenceCheck ->
                    navigationHandler?.navigate(Destinations.PRESENCE_CHECK) { launchSingleTop = true }
                SettingsEvent.NavigateToSecretCode ->
                    navigationHandler?.navigate(Destinations.HIDDEN_CODE) { launchSingleTop = true }
                SettingsEvent.NavigateToTerms -> openTermsPage(context, notifier)
                is SettingsEvent.RequestBiometricAuthentication ->
                    if (authenticate != null) {
                        authenticate(event.cipher)
                    } else {
                        viewModel.onBiometricAuthenticationFailed()
                    }
                SettingsEvent.OpenBiometricEnrollmentSettings ->
                    if (!context.openBiometricEnrollment()) {
                        viewModel.onBiometricEnrollmentLaunchFailed()
                    }
                SettingsEvent.DisplayNameSaved -> notifier.success(R.string.settings_name_saved)
                SettingsEvent.PickProfilePicture -> pickPicture()
                SettingsEvent.ProfilePictureFailed -> notifier.error(R.string.settings_profile_picture_failed)
                SettingsEvent.OpenNotificationSettings ->
                    if (!context.openNotificationSettings()) {
                        viewModel.onSystemSettingsLaunchFailed()
                    }
                SettingsEvent.OpenSecuritySettings ->
                    if (!context.openSecuritySettings()) {
                        viewModel.onSystemSettingsLaunchFailed()
                    }
                SettingsEvent.OpenFullScreenIntentSettings ->
                    if (!context.openFullScreenIntentSettings()) {
                        viewModel.onSystemSettingsLaunchFailed()
                    }
                SettingsEvent.OpenOverlaySettings ->
                    if (!context.openOverlaySettings()) {
                        viewModel.onSystemSettingsLaunchFailed()
                    }
                SettingsEvent.OpenPhoneSettings ->
                    if (!context.openPhoneSettings()) {
                        viewModel.onSystemSettingsLaunchFailed()
                    }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(
                if (uiState.isAnyModalVisible && modalHazeState != null) {
                    Modifier.hazeSource(modalHazeState)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        when {
            uiState.isLoading -> SettingsLoading()
            uiState.loadFailed && !pageStandsAlone -> SettingsError(onRetry = viewModel::load)
            page != null -> page(uiState)
            else -> SettingsContent(
                modifier = Modifier.widthIn(max = Dimensions.contentMaxWidth),
                state = uiState,
                bottomContentPadding = bottomContentPadding,
                onBack = onBack,
                onEditDisplayName = viewModel::onEditDisplayNameClicked,
                onChangePin = viewModel::onChangePinClicked,
                onDuressPin = viewModel::onDuressPinClicked,
                onPresenceCheck = viewModel::onPresenceCheckClicked,
                onSecretCode = viewModel::onSecretCodeClicked,
                onBiometricToggle = viewModel::onBiometricToggled,
                onLockTimeoutClick = viewModel::onLockTimeoutClicked,
                onLinkPreviewToggle = viewModel::onLinkPreviewToggled,
                onIncognitoKeyboardToggle = viewModel::onIncognitoKeyboardToggled,
                onScreenSecurityToggle = viewModel::onScreenSecurityToggled,
                onDefaultChatTimerClick = viewModel::onDefaultChatTimerClicked,
                onMediaQualityClick = viewModel::onMediaQualityClicked,
                onDoubleTapClick = viewModel::onDoubleTapClicked,
                onMessageTextSizeClick = viewModel::onMessageTextSizeClicked,
                onSetScreenLock = viewModel::onSetScreenLockClicked,
                onAllowNotificationsClick = viewModel::onAllowNotificationsClicked,
                onAllowFullScreenIntentClick = viewModel::onAllowFullScreenIntentClicked,
                onAllowLockScreenCallsClick = viewModel::onAllowLockScreenCallsClicked,
                onAutoLaunchClick = viewModel::onAutoLaunchClicked,
                onCreateBackupClick = { navigationHandler?.navigate(Destinations.BACKUP_CREATE) { launchSingleTop = true } },
                onTransferClick = { navigationHandler?.navigate(Destinations.TRANSFER_SEND) { launchSingleTop = true } },
                onLinkedDevicesClick = { navigationHandler?.navigate(Destinations.LINKED_DEVICES) { launchSingleTop = true } },
                onStorageClick = { navigationHandler?.navigate(Destinations.STORAGE) { launchSingleTop = true } },
                onPrivacyLevelClick = { navigationHandler?.navigate(Destinations.TOR_SETTINGS) { launchSingleTop = true } },
                capabilities = viewModel.capabilities,
                backupReminderRow = backupReminderRow,
                appearanceRow = appearanceRow,
                subscriptionSection = subscriptionSection,
                diagnosticsRows = diagnosticsRows,
                onLanguageClick = viewModel::onLanguageClicked,
                onTermsClick = viewModel::onTermsClicked,
                onLicencesClick = { navigationHandler?.navigate(Destinations.LICENCES) { launchSingleTop = true } },
                onDeleteAccountClick = { navigationHandler?.navigate(Destinations.DELETE_ACCOUNT) { launchSingleTop = true } },
            )
        }
    }

    if (uiState.isEditingDisplayName) {
        DisplayNameModal(
            currentName = uiState.displayName,
            draft = uiState.displayNameDraft,
            isSaving = uiState.isSavingDisplayName,
            errorMessage = uiState.displayNameError?.let { stringResource(it.messageRes()) },
            onDraftChange = viewModel::onDisplayNameDraftChanged,
            onSave = viewModel::onDisplayNameSaveClicked,
            onCancel = viewModel::onDisplayNameEditCancelled,
            avatarUrl = uiState.avatarUrl,
            picture = uiState.ownPicture,
            pictureDraft = uiState.pictureDraft,
            onChangePicture = viewModel::onChangePictureClicked,
            onRemovePicture = viewModel::onRemovePictureClicked,
            hazeState = modalHazeState,
        )
    }

    if (uiState.showLockTimeoutModal) {
        LockTimeoutModal(
            selected = uiState.lockTimeout,
            onSelect = viewModel::onLockTimeoutSelected,
            onDismiss = viewModel::onLockTimeoutModalDismissed,
            hazeState = modalHazeState,
        )
    }

    if (uiState.showMediaQualityModal) {
        MediaQualityModal(
            selected = uiState.mediaQuality,
            onSelect = viewModel::onMediaQualitySelected,
            onDismiss = viewModel::onMediaQualityModalDismissed,
            hazeState = modalHazeState,
        )
    }

    if (uiState.showDefaultChatTimerSheet) {
        ChatTimerSheet(
            currentSecs = uiState.defaultChatTimerSecs,
            onChoose = viewModel::onDefaultChatTimerSelected,
            onDismiss = viewModel::onDefaultChatTimerSheetDismissed,
            hazeState = modalHazeState,
            title = R.string.settings_privacy_default_timer,
            explainer = R.string.settings_privacy_default_timer_sheet_explainer,
        )
    }

    if (uiState.showMessageTextSizeModal) {
        MessageTextSizeModal(
            selected = uiState.messageTextSize,
            onSelect = viewModel::onMessageTextSizeSelected,
            onDismiss = viewModel::onMessageTextSizeModalDismissed,
            hazeState = modalHazeState,
        )
    }

    if (uiState.showDoubleTapModal) {
        DoubleTapModal(
            selected = uiState.doubleTap,
            onSelect = viewModel::onDoubleTapSelected,
            onDismiss = viewModel::onDoubleTapModalDismissed,
            hazeState = modalHazeState,
        )
    }

    if (uiState.showLanguageModal) {
        LanguageSelectionModal(
            languages = uiState.availableLanguages,
            onLanguageSelected = viewModel::onLanguageSelected,
            onDismiss = viewModel::onLanguageModalDismissed,
            hazeState = modalHazeState,
        )
    }

    InfoModal(
        isVisible = uiState.showPictureNotice,
        title = stringResource(R.string.settings_profile_picture_notice_title),
        message = stringResource(R.string.settings_profile_picture_notice_body),
        primaryButtonText = stringResource(R.string.settings_profile_change_picture),
        secondaryButtonText = stringResource(R.string.button_cancel),
        onPrimaryClick = viewModel::onPictureNoticeConfirmed,
        onSecondaryClick = viewModel::onPictureNoticeDismissed,
        onDismiss = viewModel::onPictureNoticeDismissed,
        hazeState = modalHazeState,
    )

    // Reuses the onboarding copy and modal: this is the same "you have no biometrics enrolled,
    // go to device settings" situation the Biometrics screen already handles.
    InfoModal(
        isVisible = uiState.showBiometricEnrollmentPrompt,
        title = stringResource(R.string.biometric_settings_modal_title),
        message = stringResource(R.string.biometric_settings_modal_message),
        primaryButtonText = stringResource(R.string.biometric_settings_modal_ok),
        secondaryButtonText = stringResource(R.string.biometric_settings_modal_cancel),
        onPrimaryClick = viewModel::onBiometricEnrollmentAccepted,
        onSecondaryClick = viewModel::onBiometricEnrollmentPromptDismissed,
        onDismiss = viewModel::onBiometricEnrollmentPromptDismissed,
        hazeState = modalHazeState,
    )
}

// render paths

@Composable
internal fun SettingsLoading(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
        )
        Text(
            text = stringResource(R.string.settings_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            modifier = Modifier.padding(top = Dimensions.spacingMedium),
        )
    }
}

@Composable
internal fun SettingsError(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ErrorState(
        title = stringResource(R.string.error_state_settings_title),
        message = stringResource(R.string.error_state_body_device),
        onRetry = onRetry,
        modifier = modifier,
    )
}

@Composable
internal fun SettingsContent(
    state: SettingsUiState,
    bottomContentPadding: Dp,
    onEditDisplayName: () -> Unit,
    onChangePin: () -> Unit,
    onDuressPin: () -> Unit,
    onPresenceCheck: () -> Unit,
    onSecretCode: () -> Unit,
    onBiometricToggle: (Boolean) -> Unit,
    onLockTimeoutClick: () -> Unit,
    onLinkPreviewToggle: (Boolean) -> Unit,
    onIncognitoKeyboardToggle: (Boolean) -> Unit,
    onScreenSecurityToggle: (Boolean) -> Unit,
    onDefaultChatTimerClick: () -> Unit,
    onMediaQualityClick: () -> Unit,
    onDoubleTapClick: () -> Unit,
    onMessageTextSizeClick: () -> Unit,
    onSetScreenLock: () -> Unit,
    onAllowNotificationsClick: () -> Unit,
    onAllowFullScreenIntentClick: () -> Unit,
    onAllowLockScreenCallsClick: () -> Unit,
    onAutoLaunchClick: () -> Unit,
    onCreateBackupClick: () -> Unit,
    onTransferClick: () -> Unit,
    onLinkedDevicesClick: () -> Unit,
    onStorageClick: () -> Unit,
    onPrivacyLevelClick: () -> Unit,
    onLanguageClick: () -> Unit,
    onTermsClick: () -> Unit,
    onLicencesClick: () -> Unit,
    onDeleteAccountClick: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    capabilities: PlatformCapabilities = PlatformCapabilities,
    // A slot, so the content stays free of the Hilt view model behind the reminder row
    backupReminderRow: @Composable () -> Unit = {},
    appearanceRow: @Composable () -> Unit = {},
    subscriptionSection: @Composable () -> Unit = {},
    diagnosticsRows: @Composable () -> Unit = {},
) {
    Column(modifier = modifier.fillMaxSize()) {
        // The same header as the other tabs: fixed, with the title in the same face and size
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = Dimensions.contentPaddingHorizontal,
                    vertical = Dimensions.tabHeaderVerticalPadding,
                )
                .minimumInteractiveComponentSize(),
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.semantics { role = Role.Button }) {
                    NyxIcon(
                        glyph = NyxIcons.ChevronLeft,
                        contentDescription = stringResource(R.string.settings_content_desc_back),
                        modifier = Modifier.size(Dimensions.iconSizeMedium),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_title),
                fontSize = 36.sp,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Normal,
                letterSpacing = tracked((-1.8).sp),
                fontFamily = BricolageGrotesque,
                modifier = Modifier.semantics { heading() },
            )
        }

        val scrollState = rememberScrollState()
        ScrollbarOverlay(scrollState, Modifier.weight(1f)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = Dimensions.contentPaddingHorizontal)
                    .padding(
                        top = Dimensions.tabListTopPadding,
                        // Clears the translucent nav bar this column scrolls behind.
                        bottom = bottomContentPadding + Dimensions.bottomBarContentSpacing,
                    ),
                verticalArrangement = Arrangement.spacedBy(Dimensions.sectionGap),
            ) {
                ProfileSection(
                    state = state,
                    onEditDisplayName = onEditDisplayName,
                )

                subscriptionSection()

                SecuritySection(
                    state = state,
                    onChangePin = onChangePin,
                    onDuressPin = onDuressPin,
                    onPresenceCheck = onPresenceCheck,
                    onSecretCode = onSecretCode,
                    onBiometricToggle = onBiometricToggle,
                    onLockTimeoutClick = onLockTimeoutClick,
                    onSetScreenLock = onSetScreenLock,
                    capabilities = capabilities,
                )

                BackupTransferSection(
                    onCreateBackupClick = onCreateBackupClick,
                    onTransferClick = onTransferClick,
                    onLinkedDevicesClick = onLinkedDevicesClick,
                    reminderRow = backupReminderRow,
                    capabilities = capabilities,
                )

                if (capabilities.canManageStorage) StorageSection(onStorageClick = onStorageClick)

                ChatsSection(state = state, onMediaQualityClick = onMediaQualityClick, onDoubleTapClick = onDoubleTapClick, onMessageTextSizeClick = onMessageTextSizeClick)

                PrivacySection(
                    state = state,
                    onLinkPreviewToggle = onLinkPreviewToggle,
                    onIncognitoKeyboardToggle = onIncognitoKeyboardToggle,
                    onScreenSecurityToggle = onScreenSecurityToggle,
                    onDefaultChatTimerClick = onDefaultChatTimerClick,
                    onAllowNotificationsClick = onAllowNotificationsClick,
                    onAllowFullScreenIntentClick = onAllowFullScreenIntentClick,
                    onAllowLockScreenCallsClick = onAllowLockScreenCallsClick,
                    onAutoLaunchClick = onAutoLaunchClick,
                    onPrivacyLevelClick = onPrivacyLevelClick,
                    capabilities = capabilities,
                )

                AppearanceSection(content = appearanceRow)

                LanguageSection(state = state, onLanguageClick = onLanguageClick)

                AboutSection(onTermsClick = onTermsClick, onLicencesClick = onLicencesClick, diagnosticsRows = diagnosticsRows)

                if (capabilities.canDeleteAccount) AccountSection(onDeleteAccountClick = onDeleteAccountClick)
            }
        }
    }
}

/** Localized message for a rejected rename. The ViewModel holds no Context. */
@StringRes
internal fun DisplayNameError.messageRes(): Int = when (this) {
    DisplayNameError.EMPTY -> R.string.settings_profile_error_empty
    DisplayNameError.TOO_LONG -> R.string.settings_profile_error_too_long
    DisplayNameError.SAVE_FAILED -> R.string.settings_profile_error_failed
}
