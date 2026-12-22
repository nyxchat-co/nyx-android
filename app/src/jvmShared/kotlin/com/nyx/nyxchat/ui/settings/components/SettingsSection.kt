package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * A titled group of settings rows on a single glass card.
 *
 * Slot-based rather than variant-based: a section is only ever "a heading plus some rows", and
 * what those rows are differs completely between Profile and Security.
 */
@Composable
fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSectionTitle(title)

        SettingsCard {
            Column(modifier = Modifier.padding(vertical = Dimensions.spacingXSmall), content = content)
        }
    }
}

/** The heading of a [SettingsSection], and the gap below it. */
@Composable
fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        // Announced as a heading so a screen reader user can jump between sections
        // instead of walking every row.
        modifier = Modifier.semantics { heading() },
    )

    Spacer(modifier = Modifier.height(Dimensions.settingsSectionHeaderSpacing))
}

/** The outline of a settings card. */
val SettingsCardShape = RoundedCornerShape(Dimensions.cornerRadiusXLarge)

/** The glass fill and hairline of a [SettingsSection], for a card that stands on its own. */
@Composable
fun SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SURFACE_ALPHA),
                shape = SettingsCardShape,
            )
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.BORDER_ALPHA),
                shape = SettingsCardShape,
            ),
        content = content,
    )
}

/**
 * Hairline between two rows in the same [SettingsSection].
 *
 * Inset to the row's text column so it reads as a separator rather than a card edge.
 */
@Composable
fun SettingsSectionDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = Dimensions.settingsRowHorizontalPadding),
        thickness = Dimensions.borderWidthThin,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.DIVIDER_ALPHA),
    )
}
