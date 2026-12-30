package com.nyx.nyxchat.ui.window.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.chat.ReactionRules
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.DoubleTapKind
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.ui.appearance.AppearanceViewModel
import com.nyx.nyxchat.ui.appearance.ThemeChoiceCards
import com.nyx.nyxchat.ui.chat.chatWallpaper
import com.nyx.nyxchat.ui.chat.components.OwnMessageRow
import com.nyx.nyxchat.ui.components.AvatarGradient
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.settings.SettingsUiState
import com.nyx.nyxchat.ui.settings.SettingsViewModel
import com.nyx.nyxchat.ui.settings.components.labelRes
import com.nyx.nyxchat.ui.settings.components.valueText
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.LocalMessageTextSize
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.window.WindowIconButton

private val NameText = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = 24.sp, lineHeight = 30.sp)

@Composable
internal fun ProfilePage(state: SettingsUiState, viewModel: SettingsViewModel, back: SettingsBack?) {
    val colors = NyxTheme.colors
    SettingsPage(stringResource(SettingsTopic.PROFILE.titleRes()), back) {
        SettingsCard {
            Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                AvatarImage(
                    name = state.displayName,
                    seed = AvatarGradient.OWN_SEED,
                    imageUrl = state.avatarUrl,
                    avatar = state.ownPicture,
                    size = 84.dp,
                    cornerRadius = 26.dp,
                    contentDescription = stringResource(R.string.settings_profile_avatar_description),
                )
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_profile_display_name_label), style = RowDetail, color = colors.contentSecondary)
                    Text(state.displayName, style = NameText.copy(letterSpacing = tracked((-1.2).sp)), color = colors.content)
                }
                WindowIconButton(NyxIcons.Pencil, stringResource(R.string.settings_profile_edit), viewModel::onEditDisplayNameClicked)
            }
        }
        SettingsCard {
            SettingsRow(
                label = stringResource(R.string.settings_profile_change_picture),
                detail = stringResource(R.string.desktop_settings_picture_summary),
                // The name's panel holds the picture until it is saved, so it opens with the choosing
                onClick = {
                    viewModel.onEditDisplayNameClicked()
                    viewModel.onChangePictureClicked()
                },
                trailing = { RowGlyph(NyxIcons.ChevronRight) },
            )
        }
    }
}

@Composable
internal fun SecurityPage(state: SettingsUiState, viewModel: SettingsViewModel, back: SettingsBack?) {
    SettingsPage(stringResource(SettingsTopic.SECURITY.titleRes()), back) {
        SettingsCard {
            SettingsRow(
                label = stringResource(R.string.settings_security_change_pin),
                detail = stringResource(R.string.settings_security_change_pin_description),
                onClick = viewModel::onChangePinClicked,
                trailing = { RowGlyph(NyxIcons.ChevronRight) },
            )
            RowLine()
            val lockAfter = stringResource(R.string.settings_security_lock_after)
            SettingsRow(
                label = lockAfter,
                detail = stringResource(if (state.lockTimeoutError) R.string.settings_lock_timeout_error else R.string.settings_security_lock_after_description),
                trailing = {
                    ValueMenu(lockAfter, AppLockTimeout.entries, state.lockTimeout, { stringResource(it.labelRes()) }, viewModel::onLockTimeoutSelected)
                },
            )
        }
        SettingsCard {
            SettingsRow(
                label = stringResource(R.string.settings_security_duress_pin),
                detail = stringResource(R.string.desktop_duress_description),
                onClick = viewModel::onDuressPinClicked,
                trailing = { RowGlyph(NyxIcons.ChevronRight) },
            )
            RowLine()
            SettingsRow(
                label = stringResource(R.string.settings_security_secret_code),
                detail = stringResource(R.string.settings_security_secret_code_description),
                onClick = viewModel::onSecretCodeClicked,
                trailing = { RowGlyph(NyxIcons.ChevronRight) },
            )
        }
    }
}

@Composable
internal fun ChatsPage(state: SettingsUiState, viewModel: SettingsViewModel, back: SettingsBack?) {
    SettingsPage(stringResource(SettingsTopic.CHATS.titleRes()), back) {
        SettingsCard {
            val textSize = stringResource(R.string.settings_message_text_size)
            SettingsRow(
                label = textSize,
                detail = stringResource(R.string.settings_message_text_size_description),
                trailing = {
                    ValueMenu(textSize, MessageTextSize.entries, state.messageTextSize, { stringResource(it.labelRes()) }, viewModel::onMessageTextSizeSelected)
                },
            )
            RowLine()
            Box(Modifier.fillMaxWidth().chatWallpaper(true).padding(horizontal = 16.dp, vertical = 18.dp)) {
                CompositionLocalProvider(LocalMessageTextSize provides state.messageTextSize) {
                    OwnMessageRow(
                        content = stringResource(R.string.settings_message_text_size_sample),
                        time = "10:22",
                        status = MessageStatus.SENT,
                        startsRun = true,
                    )
                }
            }
        }
        SettingsCard {
            val quality = stringResource(R.string.settings_media_quality)
            SettingsRow(
                label = quality,
                detail = stringResource(R.string.settings_media_quality_description),
                trailing = {
                    ValueMenu(quality, MediaQuality.entries, state.mediaQuality, { stringResource(it.labelRes()) }, viewModel::onMediaQualitySelected)
                },
            )
            RowLine()
            val doubleClick = stringResource(R.string.desktop_double_click)
            SettingsRow(
                label = doubleClick,
                detail = stringResource(R.string.desktop_double_click_description),
                trailing = {
                    ValueMenu(doubleClick, doubleClickChoices(state.doubleTap), state.doubleTap, { it.valueText() }) { choice ->
                        viewModel.onDoubleTapSelected(choice, closeModal = true)
                    }
                },
            )
        }
    }
}

/** Every reaction a double click can set, then the other actions; each keeps the emoji of [held] for the next reaction. */
private fun doubleClickChoices(held: DoubleTapChoice): List<DoubleTapChoice> = ReactionRules.QUICK_EMOJI.map { DoubleTapChoice(DoubleTapKind.REACT, it) } +
    DoubleTapKind.entries.filter { it != DoubleTapKind.REACT }.map { held.copy(kind = it) }

@Composable
internal fun AppearancePage(state: SettingsUiState, viewModel: SettingsViewModel, back: SettingsBack?, appearance: AppearanceViewModel = hiltViewModel()) {
    val mode by appearance.mode.collectAsStateWithLifecycle()
    SettingsPage(stringResource(SettingsTopic.APPEARANCE.titleRes()), back) {
        ThemeChoiceCards(selected = mode, onSelect = appearance::select, low = true)
        SettingsCard {
            val language = stringResource(R.string.settings_language_label)
            SettingsRow(
                label = language,
                detail = stringResource(R.string.settings_language_description),
                // The languages have a search of their own, which a menu would not
                trailing = { ValueButton(language, state.currentLanguage?.displayName.orEmpty()) { viewModel.onLanguageClicked() } },
            )
        }
    }
}

@Composable
internal fun AboutPage(viewModel: SettingsViewModel, onLicences: () -> Unit, back: SettingsBack?) {
    val colors = NyxTheme.colors
    SettingsPage(stringResource(SettingsTopic.ABOUT.titleRes()), back) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painter = painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.size(72.dp))
            Column {
                Text(stringResource(R.string.app_name), style = NameText.copy(letterSpacing = tracked((-1.2).sp)), color = colors.content)
                val version = stringResource(R.string.settings_about_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                Text(stringResource(R.string.desktop_version, version), style = RowDetail, color = colors.contentSecondary)
            }
        }
        SettingsCard {
            SettingsRow(
                label = stringResource(R.string.settings_about_terms),
                detail = stringResource(R.string.settings_about_terms_description),
                onClick = viewModel::onTermsClicked,
                trailing = { RowGlyph(NyxIcons.ExternalLink) },
            )
            RowLine()
            SettingsRow(
                label = stringResource(R.string.settings_about_licences),
                detail = stringResource(R.string.settings_about_licences_description),
                onClick = onLicences,
                trailing = { RowGlyph(NyxIcons.ChevronRight) },
            )
        }
    }
}
