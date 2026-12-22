package com.nyx.nyxchat.ui.whistles.directory

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.whistles.WhistleError

internal val previewOrganizations = listOf(
    OrgListItemUi(
        id = "org_demo_news",
        name = "Demo News",
        description = "An investigative desk covering public procurement and municipal contracts.",
        logoUrl = null,
        verified = true,
        active = true,
        responseTimeHint = "Usually replies within 2 working days",
        kind = "media",
        topics = listOf("corruption", "public_procurement"),
        languages = listOf("en", "sr"),
        countries = listOf("RS"),
    ),
    OrgListItemUi(
        id = "org_watchdog",
        name = "Građanska mreža za transparentnost",
        description = "Nevladina organizacija koja prati javne nabavke i rad lokalnih samouprava.",
        logoUrl = null,
        verified = false,
        active = true,
        responseTimeHint = null,
        kind = "ngo",
        topics = listOf("public_procurement"),
        languages = listOf("sr"),
        countries = listOf("RS"),
    ),
    OrgListItemUi(
        id = "org_paused",
        name = "Northern Labour Bureau",
        description = "Workplace safety and labour rights reporting.",
        logoUrl = null,
        verified = true,
        active = false,
        responseTimeHint = "Usually replies within a week",
        kind = "union",
        topics = listOf("labour", "health"),
        languages = listOf("en", "de"),
        countries = emptyList(),
    ),
)

private val previewState = OrgDirectoryUiState(
    isLoading = false,
    organizations = previewOrganizations,
    visibleOrganizations = previewOrganizations,
    facets = OrgFacets(
        kinds = listOf(FacetOption("media", 1), FacetOption("ngo", 1), FacetOption("union", 1)),
        topics = listOf(FacetOption("corruption", 1), FacetOption("labour", 1)),
        languages = listOf(FacetOption("de", 1), FacetOption("en", 2), FacetOption("sr", 2)),
        countries = listOf(FacetOption("RS", 2)),
    ),
)

@Composable
private fun PreviewDirectory(state: OrgDirectoryUiState) {
    MyApplicationTheme {
        OrgDirectoryContent(
            state = state,
            onBackClick = {},
            onSearchQueryChange = {},
            filterActions = DirectoryFilterActions(
                onKindToggle = {},
                onAllKindsClick = {},
                onTopicToggle = {},
                onLanguageToggle = {},
                onCountryToggle = {},
                onClearClick = {},
            ),
            onRefresh = {},
            onRetryClick = {},
            onOrganizationClick = {},
        )
    }
}

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDirectoryContentPreview() {
    PreviewDirectory(previewState)
}

@Preview(name = "Loading", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDirectoryLoadingPreview() {
    PreviewDirectory(OrgDirectoryUiState())
}

@Preview(name = "Empty directory", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDirectoryEmptyPreview() {
    PreviewDirectory(OrgDirectoryUiState(isLoading = false))
}

/** No cache to fall back on, so the failure owns the screen and offers a retry. */
@Preview(name = "Unreachable", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDirectoryUnreachablePreview() {
    PreviewDirectory(
        OrgDirectoryUiState(isLoading = false, error = WhistleError.DIRECTORY_UNAVAILABLE),
    )
}

/** A verified cache is on screen while the refresh could not reach the mediator. */
@Preview(name = "Offline hint", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDirectoryOfflinePreview() {
    PreviewDirectory(previewState.copy(error = WhistleError.DIRECTORY_UNAVAILABLE))
}

/**
 * The one banner that must never read as "you are offline": the document arrived and was
 * rejected, and no retry is offered because retrying cannot make a bad signature good.
 */
@Preview(name = "Bad signature", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDirectoryBadSignaturePreview() {
    PreviewDirectory(previewState.copy(error = WhistleError.SIGNATURE_INVALID))
}

@Preview(name = "No matches", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDirectoryNoMatchesPreview() {
    PreviewDirectory(
        previewState.copy(searchQuery = "zzz", visibleOrganizations = emptyList()),
    )
}
