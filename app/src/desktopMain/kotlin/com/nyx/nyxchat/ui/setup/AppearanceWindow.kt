package com.nyx.nyxchat.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.appearance.AppearanceViewModel
import com.nyx.nyxchat.ui.appearance.ThemeChoiceCards
import com.nyx.nyxchat.ui.navigation.NavigationHandler

/** Setup on a computer: how Nyx looks. A tap on a card applies it on the spot, and Continue stores the one shown, so that linking leaves it. */
@Composable
fun AppearanceWindow(navigationHandler: NavigationHandler, viewModel: AppearanceViewModel = hiltViewModel()) {
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    SetupFrame(
        footer = {
            SetupContinue(
                text = stringResource(R.string.appearance_setup_continue),
                onClick = {
                    viewModel.select(mode)
                    navigationHandler.navigate(Destinations.LINK_JOIN) { popUpTo(Destinations.APPEARANCE_SETUP) { inclusive = true } }
                },
            )
        },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(28.dp)) {
            SetupHeading(stringResource(R.string.appearance_setup_title), stringResource(R.string.appearance_setup_subtitle), textWidth = 400.dp)
            ThemeChoiceCards(selected = mode, onSelect = viewModel::select, modifier = Modifier.widthIn(max = 480.dp), low = true)
        }
    }
}
