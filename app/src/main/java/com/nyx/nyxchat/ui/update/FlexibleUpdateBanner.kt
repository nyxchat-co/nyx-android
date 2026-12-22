package com.nyx.nyxchat.ui.update

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction

/**
 * The quiet update banner at the top of the signed-in app ([FlexibleUpdateViewModel]): "A new version is
 * available" with Update, then the background download, then "Restart to update". It draws
 * nothing while the mediator refuses this build, and nothing for a version the user dismissed. An urgent update speaks in the error tone, with no close.
 * Compose it only past the PIN, at the top of the app above every screen's header.
 */
@Composable
fun FlexibleUpdateBannerHost(
    modifier: Modifier = Modifier,
    viewModel: FlexibleUpdateViewModel = hiltViewModel(),
) {
    val banner by viewModel.banner.collectAsStateWithLifecycle()
    val urgent by viewModel.urgent.collectAsStateWithLifecycle()
    val openUpdate = rememberOpenUpdate(viewModel.channel)
    // Play's consent dialog answers through the install state, so the result needs no handling
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}

    LaunchedEffect(viewModel) { viewModel.refresh() }

    FlexibleUpdateBanner(
        update = banner,
        urgent = urgent,
        onUpdate = { viewModel.onUpdateTapped(launcher, openUpdate) },
        onRestart = viewModel::onRestartTapped,
        onDismiss = viewModel::onDismissed,
        modifier = modifier,
    )
}

/** The banner itself, for the state [update]; [FlexibleUpdate.None] draws nothing. */
@Composable
internal fun FlexibleUpdateBanner(
    update: FlexibleUpdate,
    onUpdate: () -> Unit,
    onRestart: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    urgent: Boolean = false,
) {
    if (update == FlexibleUpdate.None) return
    WhistleBanner(
        message = stringResource(
            when {
                update is FlexibleUpdate.Downloading -> R.string.update_flexible_downloading
                update is FlexibleUpdate.Downloaded -> R.string.update_flexible_ready
                urgent -> R.string.update_urgent_message
                else -> R.string.update_flexible_available
            },
        ),
        modifier = modifier,
        action = {
            when (update) {
                is FlexibleUpdate.Available -> WhistleBannerAction(
                    label = stringResource(R.string.update_required_action),
                    onClick = onUpdate,
                )
                is FlexibleUpdate.Downloaded -> WhistleBannerAction(
                    label = stringResource(R.string.update_flexible_restart),
                    onClick = onRestart,
                )
                else -> Unit
            }
            if (!urgent) {
                IconButton(onClick = onDismiss) {
                    NyxIcon(
                        glyph = NyxIcons.X,
                        contentDescription = stringResource(R.string.update_flexible_dismiss),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        },
    )
}
