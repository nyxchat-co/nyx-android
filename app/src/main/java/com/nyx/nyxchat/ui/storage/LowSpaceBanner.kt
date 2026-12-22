package com.nyx.nyxchat.ui.storage

import androidx.compose.foundation.clickable
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner

/**
 * "Phone is almost full · Nyx uses 1.2 GB" at the very top of the signed-in app, above every screen's header. Tapping it opens Storage;
 * the close button hides it for 7 days. Draws nothing while the phone has room.
 */
@Composable
fun LowSpaceBanner(
    onOpenStorage: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LowSpaceBannerViewModel = hiltViewModel(),
) {
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    val banner by viewModel.banner.collectAsStateWithLifecycle()
    val current = banner ?: return
    WhistleBanner(
        message = stringResource(R.string.storage_low_space_banner, formatBytes(current.nyxBytes)),
        modifier = modifier
            .clickable(onClickLabel = stringResource(R.string.storage_low_space_open), role = Role.Button, onClick = onOpenStorage),
        action = {
            IconButton(onClick = viewModel::onDismissed) {
                NyxIcon(
                    glyph = NyxIcons.X,
                    contentDescription = stringResource(R.string.storage_low_space_dismiss),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        },
    )
}
