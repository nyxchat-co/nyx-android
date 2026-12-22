package com.nyx.nyxchat.ui.settings.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

/**
 * Previews for the Settings row primitives.
 *
 * Large-text and RTL matter most here: a row is a label on the left and a value plus chevron on
 * the right, which is exactly the layout that breaks when the label wraps to three lines or the
 * whole thing mirrors.
 */
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsSectionPreview() {
    MyApplicationTheme {
        SettingsSection(title = "Security") {
            SettingsRow(
                label = "Change PIN",
                supportingText = "Choose a new 6-digit PIN",
                onClick = {},
                onClickLabel = "Change PIN",
            )
            SettingsSectionDivider()
            SettingsToggleRow(
                label = "Biometric unlock",
                supportingText = "Unlock Nyx with your fingerprint or face",
                checked = true,
                onCheckedChange = {},
                onToggleLabel = "Biometric unlock",
                toggleStateDescription = "On",
            )
            SettingsSectionDivider()
            SettingsRow(
                label = "Lock after",
                supportingText = "How long Nyx may stay in the background before it asks for your PIN",
                value = "5 minutes",
                onClick = {},
                onClickLabel = "Lock after",
            )
        }
    }
}

@Preview(name = "Profile — reading", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Profile — RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Profile — large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ProfileCardPreview() {
    MyApplicationTheme {
        SettingsSection(title = "Profile") {
            ProfileCard(
                displayName = "Mark Anderson",
                avatarUrl = null,
                avatar = null,
                isEditing = false,
                draft = "Mark Anderson",
                isSaving = false,
                avatarContentDescription = "Your profile picture",
                displayNameLabel = "Display name",
                placeholder = "Display name",
                editActionLabel = "Edit display name",
                saveActionLabel = "Save",
                cancelActionLabel = "Cancel",
                onEditClick = {},
                onDraftChange = {},
                onSave = {},
                onCancel = {},
            )
        }
    }
}

@Preview(name = "Profile — editing with error", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ProfileCardEditingPreview() {
    MyApplicationTheme {
        SettingsSection(title = "Profile") {
            ProfileCard(
                displayName = "Mark Anderson",
                avatarUrl = null,
                avatar = null,
                isEditing = true,
                draft = "",
                isSaving = false,
                avatarContentDescription = "Your profile picture",
                displayNameLabel = "Display name",
                placeholder = "Display name",
                editActionLabel = "Edit display name",
                saveActionLabel = "Save",
                cancelActionLabel = "Cancel",
                onEditClick = {},
                onDraftChange = {},
                onSave = {},
                onCancel = {},
                errorMessage = "Enter a display name.",
            )
        }
    }
}

@Preview(name = "Lock timeout sheet", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Lock timeout sheet — RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun LockTimeoutModalPreview() {
    MyApplicationTheme {
        LockTimeoutModal(
            selected = AppLockTimeout.FIVE_MINUTES,
            onSelect = {},
            onDismiss = {},
        )
    }
}
