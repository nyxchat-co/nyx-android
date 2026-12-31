package com.nyx.nyxchat.ui.window.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.AvatarGradient
import com.nyx.nyxchat.ui.components.AvatarImage
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.settings.SettingsViewModel
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.window.LINE_ALPHA
import com.nyx.nyxchat.ui.window.ListRow
import com.nyx.nyxchat.ui.window.RowList
import com.nyx.nyxchat.ui.window.RowTitle

/** The sections of Settings, in the order of the list; [route] is the page of one in the right pane. */
enum class SettingsTopic(val route: String) {
    PROFILE("settings/profile"),
    SECURITY("settings/security"),

    // The routes the phone's screens of the two have, which banners and rows outside Settings open too
    PRIVACY(Destinations.TOR_SETTINGS),
    CHATS("settings/chats"),
    APPEARANCE("settings/appearance"),
    COMPUTER(Destinations.LINKED_DEVICES),
    ABOUT("settings/about"),
    ;

    companion object {
        /** The section the page at [route] belongs to, or null when it is no page of one. */
        fun of(route: String?): SettingsTopic? = when (route) {
            Destinations.CHANGE_PIN, Destinations.DURESS_PIN, Destinations.HIDDEN_CODE -> SECURITY
            Destinations.TOR_ADVANCED -> PRIVACY
            Destinations.LICENCES -> ABOUT
            else -> entries.firstOrNull { it.route == route }
        }
    }
}

private val TitleText = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Normal, fontSize = 26.sp)
private val AvatarCell = 42.dp

/** The list of the Settings section: our profile on top, then the sections, the [open] one marked if any is. */
@Composable
fun SettingsListPane(open: SettingsTopic?, viewModel: SettingsViewModel, onOpen: (SettingsTopic) -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.settings_title),
            style = TitleText.copy(letterSpacing = tracked((-1.3).sp)),
            color = NyxTheme.colors.content,
            modifier = Modifier.padding(start = 18.dp, top = 10.dp, end = 10.dp).heightIn(min = 44.dp).wrapContentHeight().semantics { heading() },
        )
        RowList {
            item(key = SettingsTopic.PROFILE) {
                ListRow(highlighted = open == SettingsTopic.PROFILE, onClick = { onOpen(SettingsTopic.PROFILE) }) {
                    AvatarImage(
                        name = state.displayName,
                        seed = AvatarGradient.OWN_SEED,
                        imageUrl = state.avatarUrl,
                        avatar = state.ownPicture,
                        size = AvatarCell,
                        cornerRadius = 13.dp,
                    )
                    TopicText(state.displayName, stringResource(R.string.desktop_settings_profile_summary))
                }
            }
            item {
                Box(Modifier.padding(horizontal = 10.dp, vertical = 8.dp).fillMaxWidth().height(1.dp).background(NyxTheme.colors.content.copy(alpha = LINE_ALPHA)))
            }
            SettingsTopic.entries.filter { it != SettingsTopic.PROFILE }.forEach { topic ->
                item(key = topic) {
                    ListRow(highlighted = open == topic, onClick = { onOpen(topic) }, padding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
                        Box(Modifier.width(AvatarCell), contentAlignment = Alignment.Center) {
                            NyxIcon(glyph = topic.glyph(), contentDescription = null, tint = NyxTheme.colors.content, modifier = Modifier.size(22.dp))
                        }
                        TopicText(stringResource(topic.titleRes()), stringResource(topic.summaryRes()))
                    }
                }
            }
        }
    }
}

@Composable
private fun TopicText(title: String, summary: String) {
    Column(verticalArrangement = Arrangement.Center) {
        RowTitle(title)
        Text(summary, style = RowDetail, color = NyxTheme.colors.contentSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun SettingsTopic.glyph(): NyxGlyph = when (this) {
    SettingsTopic.PROFILE -> NyxIcons.User
    SettingsTopic.SECURITY -> NyxIcons.Lock
    SettingsTopic.PRIVACY -> NyxIcons.Shield
    SettingsTopic.CHATS -> NyxIcons.MessageCircle
    SettingsTopic.APPEARANCE -> NyxIcons.Sun
    SettingsTopic.COMPUTER -> NyxIcons.DeviceLaptop
    SettingsTopic.ABOUT -> NyxIcons.InfoCircle
}

/** The name of a section, on its row and over its page. */
internal fun SettingsTopic.titleRes(): Int = when (this) {
    SettingsTopic.PROFILE -> R.string.settings_profile_section
    SettingsTopic.SECURITY -> R.string.settings_security_section
    SettingsTopic.PRIVACY -> R.string.settings_privacy_section
    SettingsTopic.CHATS -> R.string.settings_chats_section
    SettingsTopic.APPEARANCE -> R.string.appearance_settings_section
    SettingsTopic.COMPUTER -> R.string.desktop_this_computer
    SettingsTopic.ABOUT -> R.string.settings_about_section
}

private fun SettingsTopic.summaryRes(): Int = when (this) {
    SettingsTopic.PROFILE -> R.string.desktop_settings_profile_summary
    SettingsTopic.SECURITY -> R.string.desktop_settings_security_summary
    SettingsTopic.PRIVACY -> R.string.desktop_settings_privacy_summary
    SettingsTopic.CHATS -> R.string.desktop_settings_chats_summary
    SettingsTopic.APPEARANCE -> R.string.desktop_settings_appearance_summary
    SettingsTopic.COMPUTER -> R.string.desktop_this_computer_summary
    SettingsTopic.ABOUT -> R.string.desktop_settings_about_summary
}
