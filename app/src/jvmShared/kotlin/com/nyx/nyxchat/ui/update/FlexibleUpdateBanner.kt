package com.nyx.nyxchat.ui.update

import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction

/** The banner itself, for the state [update]; [FlexibleUpdate.None] draws nothing. */
@Composable
fun FlexibleUpdateBanner(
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
