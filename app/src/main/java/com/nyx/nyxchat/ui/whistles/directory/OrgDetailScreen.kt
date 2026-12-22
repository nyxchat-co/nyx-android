package com.nyx.nyxchat.ui.whistles.directory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.components.BottomActionBar
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.ExternalLinkConfirmationModal
import com.nyx.nyxchat.ui.whistles.components.OrgLogo
import com.nyx.nyxchat.ui.whistles.components.VerifiedBadge
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import com.nyx.nyxchat.ui.whistles.organizationMessageRes
import com.nyx.nyxchat.utils.logging.Logger
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.time.LocalDate

private const val TAG = "OrgDetailScreen"

/**
 * Everything the directory publishes about one organisation, plus the decision to whistle to it.
 *
 * Links leave the app through [LocalUriHandler] rather than a WebView: a policy page rendered
 * inside Nyx would put the organisation's site inside the app's process, and a source clicking a
 * link should be able to see, in their own browser, exactly where it went.
 */
@Composable
fun OrgDetailScreen(viewModel: OrgDetailViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    OrgDetailContent(
        state = state,
        onBackClick = viewModel::onBackClicked,
        onRetryClick = viewModel::onRetry,
        onStartWhistleClick = viewModel::onStartWhistleClicked,
        // Tapping only raises the confirmation; the browser starts on [onLinkConfirmed].
        onLinkClick = viewModel::onLinkClicked,
        onLinkDismiss = viewModel::onLinkDismissed,
        onLinkConfirmed = { url ->
            viewModel.onLinkDismissed()
            // A malformed URL, or a device with nothing that can open https, throws out of the
            // handler. The link is a courtesy, so it fails quietly rather than taking the screen
            // down with it. The URL is public directory data, so logging it leaks nothing.
            runCatching { uriHandler.openUri(url) }
                .onFailure { throwable -> Logger.w(TAG, "Could not open link", throwable) }
        },
    )
}

/**
 * Stateless body of [OrgDetailScreen].
 */
@Composable
fun OrgDetailContent(
    state: OrgDetailUiState,
    onBackClick: () -> Unit,
    onRetryClick: () -> Unit,
    onStartWhistleClick: () -> Unit,
    onLinkClick: (String) -> Unit,
    onLinkDismiss: () -> Unit,
    onLinkConfirmed: (String) -> Unit,
    modifier: Modifier = Modifier,
    // The page is the blur source behind the link confirmation, registered only while it shows.
    modalHazeState: HazeState = remember { HazeState() },
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(
                if (state.pendingLinkUrl != null) Modifier.hazeSource(modalHazeState) else Modifier,
            ),
    ) {
        DetailHeader(onBackClick = onBackClick)

        Box(modifier = Modifier.weight(1f)) {
            when {
                state.isLoading -> DetailLoading()
                state.showError -> DetailError(state = state, onRetryClick = onRetryClick)
                else -> state.organization?.let { organization ->
                    DetailBody(organization = organization, onLinkClick = onLinkClick)
                }
            }
        }

        if (state.showContent) {
            StartWhistleFooter(
                enabled = state.canStartWhistle,
                onStartWhistleClick = onStartWhistleClick,
            )
        }
    }

    state.pendingLinkUrl?.let { url ->
        ExternalLinkConfirmationModal(
            url = url,
            onConfirm = { onLinkConfirmed(url) },
            onDismiss = onLinkDismiss,
            hazeState = modalHazeState,
        )
    }
}

@Composable
private fun DetailHeader(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBackClick,
            modifier = Modifier
                .size(Dimensions.minTouchTarget)
                .semantics { role = Role.Button },
        ) {
            NyxIcon(
                glyph = NyxIcons.ChevronLeft,
                contentDescription = stringResource(R.string.content_desc_back),
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }
    }
}

@Composable
private fun DetailBody(
    organization: OrgDetailUi,
    onLinkClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Dimensions.contentPaddingHorizontal)
            .padding(bottom = Dimensions.paddingLarge),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge),
    ) {
        OrganizationIdentity(organization = organization)

        if (organization.description.isNotBlank()) {
            DetailSection(title = stringResource(R.string.whistles_org_about)) {
                Text(
                    text = organization.description,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SECONDARY_ALPHA,
                    ),
                )
            }
        }

        kindLabelRes(organization.kind)?.let { kindRes ->
            DetailSection(title = stringResource(R.string.whistles_org_kind)) {
                Text(
                    text = stringResource(kindRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SECONDARY_ALPHA,
                    ),
                )
            }
        }

        val topicRes = organization.topics.mapNotNull { topicLabelRes(it) }
        if (topicRes.isNotEmpty()) {
            DetailSection(title = stringResource(R.string.whistles_org_topics)) {
                Text(
                    text = topicRes.map { stringResource(it) }.joinToString(separator = LIST_SEPARATOR),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SECONDARY_ALPHA,
                    ),
                )
            }
        }

        if (organization.languages.isNotEmpty()) {
            DetailSection(title = stringResource(R.string.whistles_org_languages)) {
                Text(
                    // Names in the reader's own locale, not the raw BCP 47 tags.
                    text = organization.languages
                        .map { tag -> languageDisplayName(tag) }
                        .joinToString(separator = LIST_SEPARATOR),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SECONDARY_ALPHA,
                    ),
                )
            }
        }

        DetailSection(title = stringResource(R.string.whistles_org_countries)) {
            Text(
                text = if (organization.countries.isEmpty()) {
                    stringResource(R.string.whistles_org_international)
                } else {
                    organization.countries.map { countryDisplayName(it) }.joinToString(separator = LIST_SEPARATOR)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = WhistleDefaults.SECONDARY_ALPHA,
                ),
            )
        }

        organization.responseTimeHint?.takeIf { it.isNotBlank() }?.let { hint ->
            DetailSection(title = stringResource(R.string.whistles_org_response_time)) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SECONDARY_ALPHA,
                    ),
                )
            }
        }

        organization.retentionDays?.takeIf { it > 0 }?.let { days ->
            DetailSection(title = stringResource(R.string.whistles_org_retention)) {
                Text(
                    text = pluralStringResource(R.plurals.whistles_org_retention_days, days, days),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SECONDARY_ALPHA,
                    ),
                )
            }
        }

        organization.policyUrl?.takeIf { it.isNotBlank() }?.let { url ->
            ExternalLinkRow(
                label = stringResource(R.string.whistles_org_policy_link),
                onClick = { onLinkClick(url) },
            )
        }

        organization.website?.takeIf { it.isNotBlank() }?.let { url ->
            ExternalLinkRow(
                label = stringResource(R.string.whistles_org_website),
                onClick = { onLinkClick(url) },
            )
        }
    }
}

/**
 * Logo, name, and how far the verification goes.
 *
 * "Not verified" is stated rather than left blank: the absence of a badge is easy to miss, and it
 * is the difference between an organisation the directory vouched for and one it did not.
 */
@Composable
private fun OrganizationIdentity(
    organization: OrgDetailUi,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.listItemSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OrgLogo(
            name = organization.name,
            logoUrl = organization.logoUrl,
            size = Dimensions.orgLogoSizeLarge,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
            ) {
                Text(
                    text = organization.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .semantics { heading() },
                )

                if (organization.verified) {
                    VerifiedBadge()
                }
            }

            Text(
                text = if (organization.verified) {
                    stringResource(R.string.whistles_org_verified)
                } else {
                    stringResource(R.string.whistles_org_unverified)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = WhistleDefaults.SUPPORTING_ALPHA,
                ),
            )

            organization.verificationMethod?.let { method ->
                Text(
                    text = stringResource(method.labelRes()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SUPPORTING_ALPHA,
                    ),
                )
            }

            organization.verifiedOn?.let { date ->
                Text(
                    text = stringResource(
                        R.string.whistles_org_verification_date,
                        verificationDateText(date),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground.copy(
                        alpha = WhistleDefaults.SUPPORTING_ALPHA,
                    ),
                )
            }
        }
    }
}

/**
 * A verification day as the reader's locale writes it.
 *
 * Resolved from `LocalResources` rather than `Locale.getDefault()` so it re-resolves when the
 * user changes the app language, which keeps the Activity alive (see `navigation.md`).
 */
@Composable
private fun verificationDateText(date: LocalDate): String {
    val locale = LocalResources.current.configuration.locales[0]
    return remember(date, locale) { formatVerificationDate(date, locale) }
}

/** A heading and whatever belongs under it. Slot-based so each section renders its own shape. */
@Composable
private fun DetailSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

/**
 * A link out to the organisation's own site.
 *
 * The label already says where it goes, so it doubles as the spoken click label; the glyph is
 * decorative.
 */
@Composable
private fun ExternalLinkRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(Dimensions.cornerRadiusXLarge)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .background(
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SURFACE_ALPHA),
                shape = shape,
            )
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                shape = shape,
            )
            .defaultMinSize(minHeight = Dimensions.settingsRowMinHeight)
            .padding(
                horizontal = Dimensions.settingsRowHorizontalPadding,
                vertical = Dimensions.settingsRowVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )

        NyxIcon(
            glyph = NyxIcons.ExternalLink,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.settingsRowTrailingIconSize),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
        )
    }
}

/**
 * The call to action, and — when the organisation is closed to new whistles — the reason it is
 * not available.
 *
 * The explanation is a live region because it appears in place of a working button; without it a
 * screen reader user would find a disabled control and no account of why.
 */
@Composable
private fun StartWhistleFooter(
    enabled: Boolean,
    onStartWhistleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BottomActionBar(modifier = modifier) {
        if (!enabled) {
            Text(
                text = stringResource(R.string.whistles_org_inactive_explanation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = WhistleDefaults.SECONDARY_ALPHA,
                ),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        GlassButton(
            text = stringResource(R.string.whistles_start_cta),
            onClick = onStartWhistleClick,
            enabled = enabled,
            fillMaxWidth = true,
            icon = null,
            modifier = Modifier
                .testTag(NyxTestTags.ORG_DETAIL_START_WHISTLE)
                .fillMaxWidth(),
            size = ButtonSize.Medium,
        )
    }
}

@Composable
private fun DetailLoading(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
        )
    }
}

@Composable
private fun DetailError(
    state: OrgDetailUiState,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val error = state.error ?: return

    ErrorState(
        title = stringResource(R.string.error_state_org_title),
        message = stringResource(error.organizationMessageRes()),
        onRetry = onRetryClick.takeIf { error.isRetryable },
        modifier = modifier,
    )
}

/** Separator between topics, between language names and between country names. */
private const val LIST_SEPARATOR = ", "
