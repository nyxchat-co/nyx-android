package com.nyx.nyxchat.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.security.usecase.GetBiometricAvailabilityUseCase
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.ui.chat.SystemLineText
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.isolateBidi
import com.nyx.nyxchat.ui.settings.components.ProfileCard
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.settings.components.SettingsSectionDivider
import com.nyx.nyxchat.ui.settings.components.SettingsToggleRow
import com.nyx.nyxchat.ui.settings.components.labelRes
import com.nyx.nyxchat.ui.settings.components.valueText
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.presence.labelRes as presenceLabelRes

// The sections of the settings list.

@Composable
internal fun ProfileSection(
    state: SettingsUiState,
    onEditDisplayName: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onChangePicture: () -> Unit,
    onRemovePicture: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.settings_profile_section),
        modifier = modifier,
    ) {
        ProfileCard(
            displayName = state.displayName,
            avatarUrl = state.avatarUrl,
            avatar = state.ownPicture,
            isEditing = state.isEditingDisplayName,
            draft = state.displayNameDraft,
            isSaving = state.isSavingDisplayName,
            avatarContentDescription = stringResource(R.string.settings_profile_avatar_description),
            displayNameLabel = stringResource(R.string.settings_profile_display_name_label),
            placeholder = stringResource(R.string.settings_profile_display_name_placeholder),
            editActionLabel = stringResource(R.string.settings_profile_edit),
            saveActionLabel = stringResource(R.string.settings_profile_save),
            cancelActionLabel = stringResource(R.string.settings_profile_cancel),
            onEditClick = onEditDisplayName,
            onDraftChange = onDraftChange,
            onSave = onSave,
            onCancel = onCancel,
            errorMessage = state.displayNameError?.let { stringResource(it.messageRes()) },
            // Polite live region: a rename result is worth announcing, but not worth
            // interrupting whatever the screen reader is mid-sentence on.
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_profile_change_picture),
            onClick = onChangePicture,
            onClickLabel = stringResource(R.string.settings_profile_change_picture),
            showChevron = false,
        )
        if (state.ownPicture != null) {
            SettingsSectionDivider()
            SettingsRow(
                label = stringResource(R.string.settings_profile_remove_picture),
                onClick = onRemovePicture,
                onClickLabel = stringResource(R.string.settings_profile_remove_picture),
                showChevron = false,
            )
        }
    }
}

@Composable
internal fun SecuritySection(
    state: SettingsUiState,
    onChangePin: () -> Unit,
    onDuressPin: () -> Unit,
    onPresenceCheck: () -> Unit,
    onSecretCode: () -> Unit,
    onBiometricToggle: (Boolean) -> Unit,
    onLockTimeoutClick: () -> Unit,
    onSetScreenLock: () -> Unit,
    capabilities: PlatformCapabilities,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.settings_security_section),
        modifier = modifier,
    ) {
        // A warning that stays while the phone has no screen lock, never a block; it opens the
        // Android screen where one is set
        if (!state.hasSecureLockScreen) {
            SettingsRow(
                label = stringResource(R.string.settings_security_no_screen_lock),
                supportingText = if (state.systemSettingsLaunchFailed) {
                    stringResource(R.string.error_unable_to_open_settings)
                } else {
                    stringResource(R.string.settings_security_no_screen_lock_description)
                },
                onClick = onSetScreenLock,
                onClickLabel = stringResource(R.string.settings_security_no_screen_lock_action),
            )
            SettingsSectionDivider()
        }
        SettingsRow(
            label = stringResource(R.string.settings_security_change_pin),
            supportingText = stringResource(R.string.settings_security_change_pin_description),
            onClick = onChangePin,
            onClickLabel = stringResource(R.string.settings_security_change_pin),
        )
        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_security_duress_pin),
            supportingText = stringResource(R.string.settings_security_duress_pin_description),
            onClick = onDuressPin,
            onClickLabel = stringResource(R.string.settings_security_duress_pin),
        )
        SettingsSectionDivider()
        if (capabilities.canCheckPresence) {
            SettingsRow(
                label = stringResource(R.string.settings_security_presence),
                supportingText = state.presenceInterval?.let { stringResource(R.string.settings_security_presence_on, stringResource(it.presenceLabelRes())) }
                    ?: stringResource(R.string.settings_security_presence_off),
                onClick = onPresenceCheck,
                onClickLabel = stringResource(R.string.settings_security_presence),
            )
            SettingsSectionDivider()
        }
        // The same text and the same row whether a secret code is set or not, or anything is hidden
        SettingsRow(
            label = stringResource(R.string.settings_security_secret_code),
            supportingText = stringResource(R.string.settings_security_secret_code_description),
            onClick = onSecretCode,
            onClickLabel = stringResource(R.string.settings_security_secret_code),
        )

        if (state.showBiometricRow) {
            SettingsSectionDivider()
            SettingsToggleRow(
                label = stringResource(R.string.settings_security_biometric),
                supportingText = when {
                    state.enrollmentLaunchFailed -> stringResource(R.string.error_unable_to_open_settings)
                    state.biometricAvailability == GetBiometricAvailabilityUseCase.Result.KEYS_UNSUPPORTED -> stringResource(R.string.biometrics_unsupported_device)
                    state.biometricError -> stringResource(R.string.settings_security_biometric_error)
                    else -> stringResource(R.string.settings_security_biometric_description)
                },
                checked = state.isBiometricEnabled,
                onCheckedChange = onBiometricToggle,
                onToggleLabel = stringResource(R.string.settings_security_biometric),
                toggleStateDescription = if (state.isBiometricEnabled) {
                    stringResource(R.string.settings_security_biometric_state_on)
                } else {
                    stringResource(R.string.settings_security_biometric_state_off)
                },
            )
        }

        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_security_lock_after),
            supportingText = if (state.lockTimeoutError) {
                stringResource(R.string.settings_lock_timeout_error)
            } else {
                stringResource(R.string.settings_security_lock_after_description)
            },
            value = stringResource(state.lockTimeout.labelRes()),
            onClick = onLockTimeoutClick,
            onClickLabel = stringResource(R.string.settings_security_lock_after),
        )
    }
}

/** Backup file and phone-to-phone transfer; each opens its own screen. A device that cannot export keeps only its linked devices row. */
@Composable
internal fun BackupTransferSection(
    onCreateBackupClick: () -> Unit,
    onTransferClick: () -> Unit,
    reminderRow: @Composable () -> Unit,
    capabilities: PlatformCapabilities,
    modifier: Modifier = Modifier,
    onLinkedDevicesClick: (() -> Unit)? = null,
) {
    SettingsSection(
        title = stringResource(if (capabilities.canExportAccount) R.string.backup_settings_section else R.string.linked_devices_title),
        modifier = modifier,
    ) {
        if (capabilities.canExportAccount) {
            SettingsRow(
                label = stringResource(R.string.backup_settings_create),
                supportingText = stringResource(R.string.backup_settings_create_description),
                onClick = onCreateBackupClick,
                onClickLabel = stringResource(R.string.backup_settings_create),
            )
            SettingsSectionDivider()
            SettingsRow(
                label = stringResource(R.string.backup_settings_transfer),
                supportingText = stringResource(R.string.backup_settings_transfer_description),
                onClick = onTransferClick,
                onClickLabel = stringResource(R.string.backup_settings_transfer),
            )
        }
        if (onLinkedDevicesClick != null) {
            if (capabilities.canExportAccount) SettingsSectionDivider()
            SettingsRow(
                label = stringResource(R.string.linked_devices_settings_row),
                supportingText = stringResource(R.string.linked_devices_settings_description),
                onClick = onLinkedDevicesClick,
                onClickLabel = stringResource(R.string.linked_devices_settings_row),
            )
        }
        if (capabilities.canExportAccount) {
            SettingsSectionDivider()
            reminderRow()
        }
    }
}

/** What Nyx keeps on this phone and how to free it; opens its own screen. */
@Composable
internal fun StorageSection(
    onStorageClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.storage_settings_section),
        modifier = modifier,
    ) {
        SettingsRow(
            label = stringResource(R.string.storage_settings_row),
            supportingText = stringResource(R.string.storage_settings_description),
            onClick = onStorageClick,
            onClickLabel = stringResource(R.string.storage_settings_row),
        )
    }
}

/** What the chats send and what a double tap does: the quality of the photos and videos, and the tap, each picked in a sheet. */
@Composable
internal fun ChatsSection(
    state: SettingsUiState,
    onMediaQualityClick: () -> Unit,
    onDoubleTapClick: () -> Unit,
    onMessageTextSizeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.settings_chats_section),
        modifier = modifier,
    ) {
        SettingsRow(
            label = stringResource(R.string.settings_media_quality),
            supportingText = stringResource(R.string.settings_media_quality_description),
            value = stringResource(state.mediaQuality.labelRes()),
            onClick = onMediaQualityClick,
            onClickLabel = stringResource(R.string.settings_media_quality),
        )
        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_double_tap),
            supportingText = stringResource(R.string.settings_double_tap_description),
            value = state.doubleTap.valueText(),
            onClick = onDoubleTapClick,
            onClickLabel = stringResource(R.string.settings_double_tap),
        )
        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_message_text_size),
            supportingText = stringResource(R.string.settings_message_text_size_description),
            value = stringResource(state.messageTextSize.labelRes()),
            onClick = onMessageTextSizeClick,
            onClickLabel = stringResource(R.string.settings_message_text_size),
        )
    }
}

/**
 * Link previews, the incognito keyboard, screen security and what Android lets Nyx show (`docs/protocols/push.md`, "Registration").
 * The last two rows appear only when Android stops a notification or a full-screen call,
 * and each opens the Android screen that allows it.
 */
@Composable
internal fun PrivacySection(
    state: SettingsUiState,
    onLinkPreviewToggle: (Boolean) -> Unit,
    onIncognitoKeyboardToggle: (Boolean) -> Unit,
    onScreenSecurityToggle: (Boolean) -> Unit,
    onDefaultChatTimerClick: () -> Unit,
    onAllowNotificationsClick: () -> Unit,
    onAllowFullScreenIntentClick: () -> Unit,
    onAllowLockScreenCallsClick: () -> Unit,
    onPrivacyLevelClick: () -> Unit,
    capabilities: PlatformCapabilities,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.settings_privacy_section),
        modifier = modifier,
    ) {
        SettingsRow(
            label = stringResource(R.string.privacy_level_title),
            supportingText = stringResource(
                when {
                    !state.isClosedAppDeliveryMissing || state.privacyLevel == PrivacyLevel.MAXIMUM -> R.string.privacy_level_row_description
                    state.googlePush == GooglePush.ABSENT -> R.string.settings_closed_app_delivery_missing_push_app
                    else -> R.string.settings_closed_app_delivery_missing
                },
            ),
            onClick = onPrivacyLevelClick,
            onClickLabel = stringResource(R.string.privacy_level_title),
        )
        SettingsSectionDivider()
        SettingsToggleRow(
            label = stringResource(R.string.settings_privacy_link_previews),
            supportingText = stringResource(R.string.settings_privacy_link_previews_description),
            checked = state.isLinkPreviewEnabled,
            onCheckedChange = onLinkPreviewToggle,
            onToggleLabel = stringResource(R.string.settings_privacy_link_previews),
            toggleStateDescription = if (state.isLinkPreviewEnabled) {
                stringResource(R.string.settings_privacy_link_previews_state_on)
            } else {
                stringResource(R.string.settings_privacy_link_previews_state_off)
            },
        )

        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_privacy_default_timer),
            supportingText = stringResource(R.string.settings_privacy_default_timer_description),
            value = if (state.defaultChatTimerSecs == 0) {
                stringResource(R.string.chat_timer_option_off)
            } else {
                SystemLineText.duration(currentLocale(), state.defaultChatTimerSecs)
            },
            onClick = onDefaultChatTimerClick,
            onClickLabel = stringResource(R.string.settings_privacy_default_timer),
        )

        if (capabilities.canHideKeyboardLearning) {
            SettingsSectionDivider()
            SettingsToggleRow(
                label = stringResource(R.string.settings_privacy_incognito_keyboard),
                supportingText = stringResource(R.string.settings_privacy_incognito_keyboard_description),
                checked = state.isIncognitoKeyboardEnabled,
                onCheckedChange = onIncognitoKeyboardToggle,
                onToggleLabel = stringResource(R.string.settings_privacy_incognito_keyboard),
                toggleStateDescription = if (state.isIncognitoKeyboardEnabled) {
                    stringResource(R.string.settings_privacy_incognito_keyboard_state_on)
                } else {
                    stringResource(R.string.settings_privacy_incognito_keyboard_state_off)
                },
            )
        }

        if (capabilities.canBlockCapture) {
            SettingsSectionDivider()
            SettingsToggleRow(
                label = stringResource(R.string.settings_privacy_screen_security),
                supportingText = stringResource(R.string.settings_privacy_screen_security_description),
                checked = state.isScreenSecurityEnabled,
                onCheckedChange = onScreenSecurityToggle,
                onToggleLabel = stringResource(R.string.settings_privacy_screen_security),
                toggleStateDescription = if (state.isScreenSecurityEnabled) {
                    stringResource(R.string.settings_privacy_screen_security_state_on)
                } else {
                    stringResource(R.string.settings_privacy_screen_security_state_off)
                },
            )
        }

        if (!state.notificationsEnabled) {
            SettingsSectionDivider()
            SettingsRow(
                label = stringResource(R.string.settings_privacy_allow_notifications),
                supportingText = if (state.systemSettingsLaunchFailed) {
                    stringResource(R.string.error_unable_to_open_settings)
                } else {
                    stringResource(R.string.settings_privacy_allow_notifications_description)
                },
                onClick = onAllowNotificationsClick,
                onClickLabel = stringResource(R.string.settings_privacy_allow_notifications),
            )
        }

        if (state.showFullScreenIntentOffer) {
            SettingsSectionDivider()
            SettingsRow(
                label = stringResource(R.string.settings_privacy_allow_full_screen),
                supportingText = if (state.systemSettingsLaunchFailed) {
                    stringResource(R.string.error_unable_to_open_settings)
                } else {
                    stringResource(R.string.settings_privacy_allow_full_screen_description)
                },
                onClick = onAllowFullScreenIntentClick,
                onClickLabel = stringResource(R.string.settings_privacy_allow_full_screen),
            )
        }

        if (state.showLockScreenCallsOffer) {
            SettingsSectionDivider()
            SettingsRow(
                label = stringResource(R.string.lock_screen_calls_title),
                supportingText = if (state.systemSettingsLaunchFailed) {
                    stringResource(R.string.error_unable_to_open_settings)
                } else {
                    stringResource(R.string.lock_screen_calls_message)
                },
                onClick = onAllowLockScreenCallsClick,
                onClickLabel = stringResource(R.string.lock_screen_calls_title),
            )
        }
    }
}

@Composable
internal fun AppearanceSection(
    content: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.appearance_settings_section),
        modifier = modifier,
    ) {
        Box(modifier = Modifier.padding(Dimensions.spacingMedium)) { content() }
    }
}

@Composable
internal fun LanguageSection(
    state: SettingsUiState,
    onLanguageClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.settings_language_section),
        modifier = modifier,
    ) {
        SettingsRow(
            label = stringResource(R.string.settings_language_label),
            supportingText = stringResource(R.string.settings_language_description),
            value = state.currentLanguage?.displayName,
            onClick = onLanguageClick,
            onClickLabel = stringResource(R.string.settings_language_label),
        )
    }
}

@Composable
internal fun AboutSection(
    onTermsClick: () -> Unit,
    onLicencesClick: () -> Unit,
    modifier: Modifier = Modifier,
    diagnosticsRows: @Composable () -> Unit = {},
) {
    SettingsSection(
        title = stringResource(R.string.settings_about_section),
        modifier = modifier,
    ) {
        // Informational: disabled so it is not announced as an actionable button, and
        // chevron-less so it does not promise a destination. It still needs `value` to render,
        // which is why the trailing slot is left empty rather than passed an empty lambda.
        SettingsRow(
            label = stringResource(R.string.settings_about_version),
            value = isolateBidi(
                stringResource(
                    R.string.settings_about_version_value,
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE,
                ),
            ),
            enabled = false,
            showChevron = false,
            onClick = {},
            onClickLabel = stringResource(R.string.settings_about_version),
        )

        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_about_terms),
            supportingText = stringResource(R.string.settings_about_terms_description),
            onClick = onTermsClick,
            onClickLabel = stringResource(R.string.settings_about_terms),
        )

        SettingsSectionDivider()
        SettingsRow(
            label = stringResource(R.string.settings_about_licences),
            supportingText = stringResource(R.string.settings_about_licences_description),
            onClick = onLicencesClick,
            onClickLabel = stringResource(R.string.settings_about_licences),
        )

        diagnosticsRows()
    }
}

@Composable
internal fun AccountSection(
    onDeleteAccountClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection(
        title = stringResource(R.string.settings_account_section),
        modifier = modifier,
    ) {
        SettingsRow(
            label = stringResource(R.string.settings_delete_account),
            supportingText = stringResource(R.string.settings_delete_account_description),
            onClick = onDeleteAccountClick,
            onClickLabel = stringResource(R.string.settings_delete_account),
        )
    }
}
