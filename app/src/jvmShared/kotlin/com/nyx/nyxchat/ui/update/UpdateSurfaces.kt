package com.nyx.nyxchat.ui.update

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction

/** The strip itself: "Update Nyx to send and receive messages", with Update. */
@Composable
fun UpdateReadOnlyBanner(
    onUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WhistleBanner(
        message = stringResource(R.string.update_required_composer_line),
        modifier = modifier,
        action = {
            WhistleBannerAction(
                label = stringResource(R.string.update_required_action),
                onClick = onUpdate,
            )
        },
    )
}

/**
 * The blocking sheet: not dismissed by Back or a tap outside, with the update as its action and
 * the read-only state as its only way out.
 */
@Composable
fun UpdateRequiredSheet(
    isVisible: Boolean,
    onUpdate: () -> Unit,
    onKeepReading: () -> Unit,
) {
    InfoModal(
        isVisible = isVisible,
        title = stringResource(R.string.update_required_title),
        message = stringResource(R.string.update_required_message),
        primaryButtonText = stringResource(R.string.update_required_action),
        secondaryButtonText = stringResource(R.string.update_required_read_only),
        onPrimaryClick = onUpdate,
        onSecondaryClick = onKeepReading,
        onDismiss = {},
        isDismissible = false,
    )
}
