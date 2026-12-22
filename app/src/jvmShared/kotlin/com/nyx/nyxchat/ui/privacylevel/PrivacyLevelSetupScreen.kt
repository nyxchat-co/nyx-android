package com.nyx.nyxchat.ui.privacylevel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.openBatterySettings
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.utils.rememberPlatformContext

/**
 * Onboarding, right after the PIN: how far Nyx goes to hide the person. No level is selected until
 * one is tapped, and Continue stays off until then. Settings -> Privacy level offers the same choice
 * later.
 */
@Composable
fun PrivacyLevelSetupScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: PrivacyLevelSetupViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = rememberPlatformContext()

    // Onboarding only moves forward, as the PIN and biometrics steps around it
    BackHandler(enabled = true) {}

    LaunchedEffect(state.done) {
        if (!state.done) return@LaunchedEffect
        if (state.batteryPromptPending) {
            openBatterySettings(context)
            viewModel.onBatteryPromptShown()
        }
        navigationHandler.navigate(viewModel.nextRoute) {
            popUpTo(Destinations.PRIVACY_LEVEL_SETUP) { inclusive = true }
        }
    }

    FloatingBottomAction(
        modifier = modifier.background(NyxTheme.colors.background),
        button = { buttonModifier ->
            GlassButton(
                text = stringResource(R.string.privacy_setup_continue),
                modifier = buttonModifier,
                onClick = viewModel::onContinueClicked,
                fillMaxWidth = true,
                enabled = state.canContinue,
                icon = null,
                size = ButtonSize.Large,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(40.dp),
        ) {
            Spacer(modifier = Modifier.height(20.dp))

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.bottomActionHorizontal),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.privacy_setup_title),
                    fontFamily = BricolageGrotesque,
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.content,
                    lineHeight = 40.sp,
                    letterSpacing = tracked((-1.8).sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.privacy_setup_subtitle),
                    fontFamily = Inter,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.contentSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.bottomActionHorizontal)
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            ) {
                state.levels.forEach { level ->
                    LevelCard(level = level, googlePush = state.googlePush, selected = level == state.selected, onSelect = { viewModel.onLevelSelected(level) })
                }
                if (state.failed) {
                    Text(
                        text = stringResource(R.string.onboarding_complete_failed),
                        fontFamily = Inter,
                        fontSize = 16.sp,
                        color = NyxTheme.colors.contentSecondary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(buttonHeight))
        }
    }
}

/** One level as a card, with the border of the appearance cards and the mark of every pick-one list: a radio button of one group. */
@Composable
private fun LevelCard(level: PrivacyLevel, googlePush: GooglePush?, selected: Boolean, onSelect: () -> Unit) {
    val shape = RoundedCornerShape(Dimensions.cornerRadiusXLarge)
    val colors = NyxTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(
                width = if (selected) Dimensions.borderWidthMedium else Dimensions.borderWidthThin,
                color = if (selected) colors.content else colors.content.copy(alpha = UNSELECTED_BORDER_ALPHA),
                shape = shape,
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(Dimensions.spacingMedium),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            Text(
                text = stringResource(level.labelRes()),
                fontFamily = Inter,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.content,
            )
            Text(
                text = stringResource(level.descriptionRes(googlePush)),
                fontFamily = Inter,
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = colors.contentSecondary,
            )
        }
        SelectionMark(selected = selected)
    }
}

private fun PrivacyLevel.labelRes(): Int = when (this) {
    PrivacyLevel.STANDARD -> R.string.privacy_level_standard
    PrivacyLevel.TOR -> R.string.privacy_level_tor
    PrivacyLevel.MAXIMUM -> R.string.privacy_level_maximum
}

/** The texts that name Google are for a build that can use it; where Google's push is absent, or not yet known, the push app is all they name. */
internal fun PrivacyLevel.descriptionRes(googlePush: GooglePush?): Int {
    val google = googlePush != null && googlePush != GooglePush.ABSENT
    return when (this) {
        PrivacyLevel.STANDARD -> if (google) R.string.privacy_level_standard_description else R.string.privacy_level_standard_description_push_app
        PrivacyLevel.TOR -> if (google) R.string.privacy_level_tor_description else R.string.privacy_level_tor_description_push_app
        PrivacyLevel.MAXIMUM -> R.string.privacy_level_maximum_description
    }
}

private const val UNSELECTED_BORDER_ALPHA = 0.25f
