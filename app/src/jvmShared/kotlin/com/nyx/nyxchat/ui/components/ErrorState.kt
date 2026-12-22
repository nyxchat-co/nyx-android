package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions

/** A second way out of [ErrorState], beside Retry. */
data class ErrorStateAction(val label: String, val onClick: () -> Unit)

/**
 * What a screen shows where its data should be when the data could not load: an icon, what failed,
 * one sentence of why, and a Retry (left out with a null [onRetry], for a failure retrying cannot fix). Centred in the space it is given, which the screen has already inset (the content area of its scaffold), and scrollable so a short
 * landscape window never clips it.
 */
@Composable
fun ErrorState(
    title: String,
    message: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    secondaryAction: ErrorStateAction? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(Dimensions.paddingXLarge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        NyxIcon(
            glyph = NyxIcons.AlertTriangle,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.iconSizeLarge),
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = ICON_ALPHA),
        )
        Spacer(Modifier.height(Dimensions.spacingMedium))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dimensions.spacingSmall))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = MESSAGE_ALPHA),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dimensions.spacingLarge))
        if (onRetry != null) {
            GlassButton(
                text = stringResource(R.string.error_action_retry),
                onClick = onRetry,
                size = ButtonSize.Small,
                icon = null,
            )
        }
        if (secondaryAction != null) {
            FlatButton(
                text = secondaryAction.label,
                onClick = secondaryAction.onClick,
                size = ButtonSize.Small,
                modifier = Modifier.padding(top = Dimensions.spacingSmall),
            )
        }
    }
}

private const val ICON_ALPHA = 0.7f
private const val MESSAGE_ALPHA = 0.7f
