package com.nyx.nyxchat.ui.paywall

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.settings.components.SettingsCard
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.Dimensions

private data class CompareRow(val label: Int, val free: Boolean)

private val compareRows = listOf(
    CompareRow(R.string.paywall_compare_reply, free = true),
    CompareRow(R.string.paywall_compare_answer, free = true),
    CompareRow(R.string.paywall_compare_start, free = false),
    CompareRow(R.string.paywall_compare_group, free = false),
)

private val MinColumnWidth = 40.dp
private const val MAX_COLUMN_SHARE = 0.35f

fun showsCompare(reason: PaywallReason, linked: Boolean): Boolean = !linked && reason != PaywallReason.CHANGE

@Composable
fun PaywallCompare(modifier: Modifier = Modifier) {
    val freeName = stringResource(R.string.subscription_plan_free)
    val paidName = stringResource(R.string.paywall_title)
    val headStyle = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val headWidth = remember(freeName, paidName, headStyle, density) {
        with(density) { listOf(freeName, paidName).map { measurer.measure(it, headStyle).size.width.toDp() } }
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall)) {
        SettingsCard {
            BoxWithConstraints {
                val widest = maxWidth * MAX_COLUMN_SHARE
                val freeWidth = headWidth[0].coerceIn(MinColumnWidth, widest)
                val paidWidth = headWidth[1].coerceIn(MinColumnWidth, widest)
                Column(
                    modifier = Modifier.padding(
                        horizontal = Dimensions.settingsRowHorizontalPadding,
                        vertical = Dimensions.settingsRowVerticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
                ) {
                    CompareLine(
                        freeWidth = freeWidth,
                        paidWidth = paidWidth,
                        modifier = Modifier.clearAndSetSemantics {},
                        label = {},
                        free = { HeadCell(freeName) },
                        paid = { HeadCell(paidName) },
                    )
                    compareRows.forEach { row ->
                        val label = stringResource(row.label)
                        val spoken = listOfNotNull(label, freeName.takeIf { row.free }, paidName).joinToString(", ")
                        CompareLine(
                            freeWidth = freeWidth,
                            paidWidth = paidWidth,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
                            label = {
                                Text(
                                    text = label,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            },
                            free = { Mark(row.free) },
                            paid = { Mark(true) },
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(R.string.paywall_compare_note),
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun CompareLine(
    freeWidth: Dp,
    paidWidth: Dp,
    modifier: Modifier,
    label: @Composable () -> Unit,
    free: @Composable () -> Unit,
    paid: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) { label() }
        Box(modifier = Modifier.width(freeWidth), contentAlignment = Alignment.Center) { free() }
        Box(modifier = Modifier.width(paidWidth), contentAlignment = Alignment.Center) { paid() }
    }
}

@Composable
private fun HeadCell(name: String) {
    Text(
        text = name,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Mark(yes: Boolean) {
    if (yes) {
        NyxIcon(glyph = NyxIcons.Check, contentDescription = null, modifier = Modifier.size(Dimensions.iconSizeSmall), tint = MaterialTheme.colorScheme.onSurface)
    } else {
        Text(text = "\u2013", color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA), style = MaterialTheme.typography.bodyMedium)
    }
}
