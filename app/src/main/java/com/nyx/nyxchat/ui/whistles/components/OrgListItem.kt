package com.nyx.nyxchat.ui.whistles.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * One organisation in the directory.
 *
 * Takes primitives rather than a `domain.whistle.model.Organization` so previews and tests can
 * build a row without a directory document, and so the row recomposes on the four fields it draws
 * instead of on any change to the model.
 *
 * An organisation that is not accepting whistles is dimmed and labelled, but stays tappable: the
 * detail screen is where "why can I not write to them" gets answered, and hiding the row would
 * read as the organisation having disappeared.
 */
@Composable
fun OrgListItem(
    name: String,
    description: String,
    logoUrl: String?,
    verified: Boolean,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    responseTimeHint: String? = null,
) {
    val contentAlpha = if (active) WhistleDefaults.LABEL_ALPHA else WhistleDefaults.INACTIVE_ALPHA
    val openLabel = stringResource(R.string.content_desc_whistle_open_org)
    val shape = RoundedCornerShape(Dimensions.cornerRadiusXLarge)

    Row(
        modifier = modifier
            .fillMaxWidth()
            // clickable before the size and padding modifiers so the ripple covers the whole
            // card rather than only the text column.
            .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onClick)
            .background(
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SURFACE_ALPHA),
                shape = shape,
            )
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                shape = shape,
            )
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .padding(Dimensions.paddingMedium),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.listItemSpacing),
        verticalAlignment = Alignment.Top,
    ) {
        // Labelled by default ("Logo of <name>"), which does repeat the name the row already
        // reads out. An unlabelled image is the worse of the two.
        OrgLogo(name = name, logoUrl = logoUrl)

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
            ) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )

                if (verified) {
                    VerifiedBadge()
                }
            }

            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
                    maxLines = DESCRIPTION_MAX_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            responseTimeHint?.takeIf { it.isNotBlank() }?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!active) {
                Text(
                    text = stringResource(R.string.whistles_org_inactive),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                )
            }
        }
    }
}

/**
 * The tick beside a verified organisation's name.
 *
 * Carries its own `contentDescription` because it is the only thing that says "verified" — the
 * word itself is not drawn on a directory row.
 */
@Composable
fun VerifiedBadge(modifier: Modifier = Modifier) {
    NyxIcon(
        glyph = NyxIcons.RosetteDiscountCheck,
        contentDescription = stringResource(R.string.content_desc_verified_badge),
        modifier = modifier.size(Dimensions.orgVerifiedBadgeSize),
        tint = NyxTheme.colors.content,
    )
}

/** Enough of the description to tell two organisations apart, without turning the row into a card. */
private const val DESCRIPTION_MAX_LINES = 2
