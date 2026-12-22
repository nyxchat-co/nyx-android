package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The warning that this phone has no screen lock: no PIN, pattern or password on the Android lock
 * screen, so whoever holds the phone is past it. Shown at the end of onboarding, and on the two
 * restore screens, which skip that end. It warns and blocks nothing; Settings keeps a row of the
 * same text while the lock is missing, which opens the Android screen where one is set.
 *
 * The title and text are the Settings row's, so the two say the same thing in every language.
 */
@Composable
fun NoScreenLockCard(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(Dimensions.cornerRadiusXLarge))
            .padding(Dimensions.paddingMedium)
            // One card for a screen reader, read as a whole
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        verticalAlignment = Alignment.Top,
    ) {
        NyxIcon(
            glyph = NyxIcons.AlertTriangle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
        )
        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall)) {
            Text(
                text = stringResource(R.string.settings_security_no_screen_lock),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = stringResource(R.string.settings_security_no_screen_lock_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}
