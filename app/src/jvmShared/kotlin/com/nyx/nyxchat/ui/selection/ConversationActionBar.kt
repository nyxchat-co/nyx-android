package com.nyx.nyxchat.ui.selection

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * One row of icon-and-label buttons, one per action of [actions], in the order given. It is the
 * panel at the bottom of a list in selection mode.
 */
@Composable
fun ConversationActionBar(
    actions: List<ConversationAction>,
    onAction: (ConversationAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glassFill(RoundedCornerShape(topStart = Dimensions.modalCornerRadius, topEnd = Dimensions.modalCornerRadius), bottomRim = false),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall, Alignment.CenterHorizontally),
        ) {
            actions.forEach { action ->
                ActionBarButton(action = action, onClick = { onAction(action) })
            }
        }
        HorizontalDivider(thickness = Dimensions.borderWidthThin, color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.DIVIDER_ALPHA))
    }
}

@Composable
private fun ActionBarButton(
    action: ConversationAction,
    onClick: () -> Unit,
) {
    val label = stringResource(action.labelRes())
    Column(
        modifier = Modifier
            .defaultMinSize(minWidth = Dimensions.minTouchTarget, minHeight = Dimensions.minTouchTarget)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dimensions.spacingMedium, vertical = Dimensions.spacingXSmall),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
    ) {
        NyxIcon(
            glyph = action.icon(),
            // The label under it names the action
            contentDescription = null,
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = NyxTheme.colors.content,
        )
        Text(
            text = label,
            fontSize = 12.sp,
            fontFamily = Inter,
            fontWeight = FontWeight.Normal,
            color = NyxTheme.colors.content,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
