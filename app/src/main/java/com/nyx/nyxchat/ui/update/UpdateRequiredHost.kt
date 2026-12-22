package com.nyx.nyxchat.ui.update

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle

/**
 * The update screens of the signed-in app ([UpdateRequiredViewModel]): Play's immediate update,
 * started while the activity is resumed, and the blocking sheet where Play offers none. Compose it
 * only past the PIN.
 */
@Composable
fun UpdateRequiredHost(viewModel: UpdateRequiredViewModel = hiltViewModel()) {
    val stage by viewModel.stage.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onPlayResult(result.resultCode)
    }

    // Play's flow cannot start from the background, so the ask waits for a resumed activity
    LaunchedEffect(stage, launcher) {
        if (stage == UpdateStage.ASKING_PLAY) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.startPlayFlow(launcher)
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }

    val openUpdate = rememberOpenUpdate(viewModel.channel)
    UpdateRequiredSheet(
        isVisible = stage == UpdateStage.SHEET,
        onUpdate = { viewModel.onUpdateTapped(launcher, openUpdate) },
        onKeepReading = viewModel::onKeepReading,
    )
}

/**
 * The strip above the signed-in app once the blocking sheet was dismissed to the read-only state:
 * the way back to the update, which the sheet no longer offers. Compose it only past the PIN,
 * beside [UpdateRequiredHost], whose view model it shares.
 */
@Composable
fun UpdateReadOnlyBannerHost(
    modifier: Modifier = Modifier,
    viewModel: UpdateRequiredViewModel = hiltViewModel(),
) {
    val stage by viewModel.stage.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.onPlayResult(result.resultCode)
    }
    val openUpdate = rememberOpenUpdate(viewModel.channel)
    if (stage == UpdateStage.READ_ONLY) {
        UpdateReadOnlyBanner(onUpdate = { viewModel.onUpdateTapped(launcher, openUpdate) }, modifier = modifier)
    }
}
