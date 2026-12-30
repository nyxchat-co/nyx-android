package com.nyx.nyxchat.ui.whistles.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.confirmationSheet
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * Warns before a directory link leaves the app.
 *
 * A policy page or a website belongs to the organisation, not to Nyx. Opening one hands that
 * organisation's own server — and everyone on the path to it — the source's IP address at a
 * moment that correlates precisely with reading about them. Nyx cannot hide that, so the only
 * honest thing is to say so first and let the source decide.
 *
 * The URL is shown in full. It is public directory data, and a source deciding whether to expose
 * their address deserves to see where to.
 *
 * `dismissOnClickOutside` is off so the platform cannot dismiss this on any stray touch, but the
 * scrim itself is clickable and dismisses. That is deliberate and one-directional: tapping outside
 * can only ever mean "stay in the app", never "open the link". The consequential answer has to be
 * the button.
 */
@Composable
fun ExternalLinkConfirmationModal(
    url: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    ModalFrame(onDismiss = onDismiss, modifier = modifier, hazeState = hazeState) {
        val look = LocalModalLook.current
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .confirmationSheet(vertical = Dimensions.paddingXLarge),
            horizontalAlignment = look.alignment,
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
        ) {
            Text(
                text = stringResource(R.string.whistles_external_link_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = look.textAlign,
            )

            Text(
                text = stringResource(R.string.whistles_external_link_body, url),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = WhistleDefaults.SECONDARY_ALPHA,
                ),
                textAlign = look.textAlign,
                modifier = Modifier.fillMaxWidth(),
            )

            ConfirmationActions(
                confirm = stringResource(R.string.whistles_external_link_confirm),
                onConfirm = onConfirm,
                cancel = stringResource(R.string.whistles_external_link_cancel),
                onCancel = onDismiss,
            )
        }
    }
}
