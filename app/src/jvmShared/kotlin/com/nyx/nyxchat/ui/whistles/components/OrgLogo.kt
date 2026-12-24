package com.nyx.nyxchat.ui.whistles.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.AvatarTile
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * An organisation's logo, falling back to its initials.
 *
 * Deliberately not [com.nyx.nyxchat.ui.components.AvatarImage]: that component seeds a colour and
 * a letter pair from a *person's* name and is tuned for chat avatars. A directory logo is artwork
 * the organisation supplied, loaded from the mediator origin only, and its fallback should read as
 * a placeholder rather than as a generated identity.
 *
 * A logo is loaded as an [OrgLogoRef], which only `OrgLogoFetcher` opens: over Tor, at the
 * mediator origin, with no redirect, a 256 KiB cap and JPEG or PNG only.
 * The app's `ImageLoader` has no disk cache at all and this request also says so, so a logo stays
 * in the memory cache only. A non-https URL is refused outright: the directory only ever publishes absolute
 * https URLs on the mediator origin, so anything else is a malformed entry rather than a logo, and
 * fetching it would be a plaintext request that names the organisation the device is looking at.
 *
 * @param name organisation name, used for the initials and as the loading placeholder.
 * @param logoUrl absolute logo URL from the verified directory entry, or null.
 * @param size edge length of the square tile.
 * @param cornerRadius corner of the tile. Defaults to the directory's rounding; the chat header
 *   and the chat list row pass their own avatar corner so the logo sits in the same shape as a
 *   person's avatar.
 * @param contentDescription spoken label, defaulting to "Logo of <name>". On a directory row the
 *   name is announced twice as a result — once for the logo, once for the heading — which is the
 *   accepted cost of never shipping an unlabelled image.
 */
@Composable
fun OrgLogo(
    name: String,
    logoUrl: String?,
    modifier: Modifier = Modifier,
    size: Dp = Dimensions.orgLogoSize,
    cornerRadius: Dp = Dimensions.cornerRadiusXLarge,
    contentDescription: String? = stringResource(R.string.content_desc_org_logo, name),
) {
    // Checked here rather than trusted from the model: the guarantee lives in the data layer, and
    // a defensive read costs one string comparison per row.
    val safeLogoUrl = logoUrl?.takeIf { it.startsWith(HTTPS_PREFIX) }

    // Starts true so the initials are what the row draws while the request is in flight, and
    // stays true for an organisation with no logo at all. Keyed on the URL so switching rows
    // in a recycled LazyColumn slot does not inherit the previous row's failure.
    var showInitials by remember(safeLogoUrl) { mutableStateOf(true) }

    AvatarTile(size = size, cornerRadius = cornerRadius, modifier = modifier, photo = !showInitials) {
        if (showInitials) {
            Text(
                text = orgInitials(name),
                style = MaterialTheme.typography.titleMedium,
                color = NyxTheme.colors.onContent,
            )
        }

        if (safeLogoUrl != null) {
            OrgLogoPicture(
                url = safeLogoUrl,
                contentDescription = contentDescription,
                onSuccess = { showInitials = false },
                onError = { showInitials = true },
            )
        }
    }
}

/**
 * Up to two initials from an organisation name.
 *
 * Skips words that carry no letters (a "—", an emoji), so "— Daily Desk" reads as "DD" rather
 * than as "—D". Every other word counts, a leading "The" included: "The Daily Desk" is "TD".
 */
internal fun orgInitials(name: String): String {
    val letters = name.trim()
        .split(' ', '\t', '\n', '-', '_')
        .mapNotNull { word -> word.firstOrNull { it.isLetter() }?.uppercase() }

    return when (letters.size) {
        0 -> "?"
        1 -> letters.first()
        else -> letters.take(MAX_INITIALS).joinToString(separator = "")
    }
}

private const val MAX_INITIALS = 2

/** Logos are fetched over TLS or not at all. */
private const val HTTPS_PREFIX = "https://"
