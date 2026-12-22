package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults

/**
 * Says that an export is being prepared (`docs/protocols/attachments.md`, "On the device"): a hand-off's copy or a save is
 * being written, which for a large video takes a few seconds, and a tap meanwhile is dropped. A
 * pill of the confirmation's surface and border with the attach control's busy spinner, announced
 * politely so a screen reader hears it once.
 */
@Composable
fun ExportPreparingIndicator(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .background(color = MaterialTheme.colorScheme.surface, shape = CircleShape)
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                shape = CircleShape,
            )
            .padding(horizontal = Dimensions.paddingLarge, vertical = Dimensions.listItemVerticalPadding)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            color = MaterialTheme.colorScheme.onSurface,
            strokeWidth = Dimensions.borderWidthMedium,
        )
        Text(
            text = stringResource(R.string.attachment_export_preparing),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
