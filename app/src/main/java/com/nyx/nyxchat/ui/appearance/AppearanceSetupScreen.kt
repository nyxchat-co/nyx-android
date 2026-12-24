package com.nyx.nyxchat.ui.appearance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * Onboarding, right after the PIN: how Nyx looks. Dark is selected, so Continue alone keeps what
 * the app has always been; a tap on another card applies it on the spot, behind this screen too,
 * and Settings -> Appearance offers the same choice later.
 */
@Composable
fun AppearanceSetupScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: AppearanceViewModel = hiltViewModel(),
) {
    val mode by viewModel.mode.collectAsStateWithLifecycle()

    // Onboarding only moves forward, as the PIN and biometrics steps around it
    BackHandler(enabled = true) {}

    FloatingBottomAction(
        modifier = modifier.background(NyxTheme.colors.background),
        button = { buttonModifier ->
            GlassButton(
                text = stringResource(R.string.appearance_setup_continue),
                modifier = buttonModifier,
                onClick = {
                    navigationHandler.navigate(Destinations.BIOMETRICS) {
                        popUpTo(Destinations.APPEARANCE_SETUP) { inclusive = true }
                    }
                },
                fillMaxWidth = true,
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
                    text = stringResource(R.string.appearance_setup_title),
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
                    text = stringResource(R.string.appearance_setup_subtitle),
                    fontFamily = Inter,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = NyxTheme.colors.contentSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            ThemeChoiceCards(
                selected = mode,
                onSelect = viewModel::select,
                modifier = Modifier.padding(horizontal = Dimensions.bottomActionHorizontal),
            )
            Spacer(modifier = Modifier.height(buttonHeight))
        }
    }
}
