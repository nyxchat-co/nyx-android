package com.nyx.nyxchat.ui.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.privacylevel.PrivacyLevelSetupUiState
import com.nyx.nyxchat.ui.privacylevel.PrivacyLevelSetupViewModel
import com.nyx.nyxchat.ui.theme.NyxTheme

private val LevelShape = RoundedCornerShape(12.dp)
private const val EDGE_ALPHA_DARK = 0.3f
private const val EDGE_ALPHA_LIGHT = 0.18f
private const val FILL_ALPHA = 0.05f

/** Setup on a computer: the level, which has to be the phone's or a higher one. */
@Composable
fun PrivacyLevelWindow(navigationHandler: NavigationHandler, viewModel: PrivacyLevelSetupViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) {
        if (!state.done) return@LaunchedEffect
        navigationHandler.navigate(stepAfterLevel(viewModel.isReturn)) { popUpTo(Destinations.PRIVACY_LEVEL_SETUP) { inclusive = true } }
    }
    PrivacyLevelWindowContent(state, viewModel::onLevelSelected, viewModel::onContinueClicked)
}

/** The look is chosen once: whoever came back to change the level goes straight to the code. */
fun stepAfterLevel(isReturn: Boolean): String = if (isReturn) Destinations.LINK_JOIN else Destinations.APPEARANCE_SETUP

@Composable
fun PrivacyLevelWindowContent(state: PrivacyLevelSetupUiState, onSelect: (PrivacyLevel) -> Unit, onContinue: () -> Unit) {
    SetupFrame(
        footer = {
            SetupContinue(
                text = stringResource(R.string.privacy_setup_continue),
                onClick = onContinue,
                enabled = state.canContinue,
                error = if (state.failed) stringResource(R.string.onboarding_complete_failed) else "",
            )
        },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp)) {
            SetupHeading(stringResource(R.string.privacy_setup_title), stringResource(R.string.desktop_setup_level_subtitle), textWidth = 520.dp)
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.levels.forEach { level -> LevelRow(level, selected = level == state.selected, onSelect = { onSelect(level) }) }
            }
        }
    }
}

@Composable
private fun LevelRow(level: PrivacyLevel, selected: Boolean, onSelect: () -> Unit) {
    val colors = NyxTheme.colors
    val quietEdge = colors.content.copy(alpha = if (colors.isDark) EDGE_ALPHA_DARK else EDGE_ALPHA_LIGHT)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(LevelShape)
            .background(colors.content.copy(alpha = FILL_ALPHA))
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.content else quietEdge, LevelShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = stringResource(level.nameRes()), style = SetupBody.copy(fontWeight = FontWeight.SemiBold, lineHeight = 20.sp), color = colors.content)
            Text(text = stringResource(level.textRes()), style = SetupCaption.copy(lineHeight = 18.sp), color = colors.contentSecondary)
        }
        Box(
            modifier = Modifier.size(18.dp).border(1.5.dp, if (selected) colors.content else quietEdge, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).background(colors.content, CircleShape))
        }
    }
}

private fun PrivacyLevel.nameRes(): Int = when (this) {
    PrivacyLevel.STANDARD -> R.string.privacy_level_standard
    PrivacyLevel.TOR -> R.string.privacy_level_tor
    PrivacyLevel.MAXIMUM -> R.string.privacy_level_maximum
}

/** The phone's texts speak of push and the battery, which a computer has no part in. */
private fun PrivacyLevel.textRes(): Int = when (this) {
    PrivacyLevel.STANDARD -> R.string.desktop_setup_level_standard
    PrivacyLevel.TOR -> R.string.desktop_setup_level_medium
    PrivacyLevel.MAXIMUM -> R.string.desktop_setup_level_maximum
}
