package com.nyx.nyxchat.ui.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Settings -> Appearance: the same cards as the setup step, on the stored choice. */
@Composable
fun AppearanceSettingsRow(
    modifier: Modifier = Modifier,
    viewModel: AppearanceViewModel = hiltViewModel(),
) {
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    ThemeChoiceCards(selected = mode, onSelect = viewModel::select, modifier = modifier)
}
