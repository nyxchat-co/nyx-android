package com.nyx.nyxchat.ui.whistles.directory

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.ui.whistles.WhistleError

/**
 * One organisation as the directory list draws it.
 *
 * A UI mirror of [Organization] rather than the domain model itself: the domain class carries
 * plain `List` fields, which Compose treats as unstable, so passing it straight into a row would
 * recompose every visible row on any directory change. `kotlinx.collections.immutable` is not a
 * dependency of this project, so `@Immutable` on a value type is the tool available.
 */
@Immutable
data class OrgListItemUi(
    val id: String,
    val name: String,
    val description: String,
    val logoUrl: String?,
    val verified: Boolean,
    val active: Boolean,
    val responseTimeHint: String?,
    val kind: String,
    val topics: List<String>,
    /** Lowercase BCP 47 primary tags of the languages the organisation reads. */
    val languages: List<String>,
    val countries: List<String>,
)

/** Maps a verified directory entry onto the row model. */
fun Organization.toListItemUi(): OrgListItemUi = OrgListItemUi(
    id = id,
    name = name,
    description = description,
    logoUrl = logoUrl,
    verified = verified,
    active = active,
    responseTimeHint = responseTimeHint,
    kind = kind,
    topics = topics,
    languages = languages,
    countries = countries,
)

/** One value a facet can filter on, and how many organisations carry it. */
@Immutable
data class FacetOption(val key: String, val count: Int)

/**
 * The values the directory offers per facet. A facet is empty until the directory holds enough
 * organisations for filtering to help (`MIN_ORGS_FOR_FACETS`) and the facet tells at least two
 * values apart.
 */
@Immutable
data class OrgFacets(
    val kinds: List<FacetOption> = emptyList(),
    val topics: List<FacetOption> = emptyList(),
    val languages: List<FacetOption> = emptyList(),
    val countries: List<FacetOption> = emptyList(),
) {
    /** The facets that live in the Filters sheet; kinds have their own chip row. */
    val hasSheetFacets: Boolean
        get() = topics.isNotEmpty() || languages.isNotEmpty() || countries.isNotEmpty()
}

/** The chosen values per facet: OR within one facet, AND across facets. */
@Immutable
data class OrgFilterSelection(
    val kinds: Set<String> = emptySet(),
    val topics: Set<String> = emptySet(),
    val languages: Set<String> = emptySet(),
    val countries: Set<String> = emptySet(),
) {
    /** Chosen values the Filters sheet holds, for the count on its button. */
    val sheetCount: Int
        get() = topics.size + languages.size + countries.size
}

/**
 * State of the organisation directory.
 *
 * Search and the filters run entirely on the device. `docs/protocols/whistles.md`, "Signed directory" forbids a server-side
 * search: a query naming the organisation a source is about to whistle to must never leave the
 * phone, so the whole verified list is fetched and narrowed locally.
 */
@Immutable
data class OrgDirectoryUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    /** Every organisation in the last verified document. */
    val organizations: List<OrgListItemUi> = emptyList(),
    /** What survives the search box and the filters. */
    val visibleOrganizations: List<OrgListItemUi> = emptyList(),
    val searchQuery: String = "",
    val facets: OrgFacets = OrgFacets(),
    val selection: OrgFilterSelection = OrgFilterSelection(),
    val error: WhistleError? = null,
) {
    val hasSearchQuery: Boolean
        get() = searchQuery.isNotBlank()

    /** The document verified but nobody in it takes whistles. */
    val showEmptyDirectory: Boolean
        get() = !isLoading && error == null && organizations.isEmpty()

    /** Nothing to show and nothing cached to fall back on, so the failure owns the screen. */
    val showFullScreenError: Boolean
        get() = !isLoading && error != null && organizations.isEmpty()

    /** There is a verified list to show, but the last refresh did not land. */
    val showErrorBanner: Boolean
        get() = error != null && organizations.isNotEmpty()

    /**
     * The cached list is being served because the mediator could not be reached.
     *
     * A rejected signature is deliberately excluded: `docs/protocols/whistles.md`, "Signed directory" discards such a
     * document whole, and calling that "you are offline" would hide the one failure a source most
     * needs to see. An expired document is excluded too: the mediator answered, and the source
     * has to learn that new whistles are paused and to check the device clock.
     */
    val showOfflineHint: Boolean
        get() = showErrorBanner && error?.isRetryable == true && error != WhistleError.DIRECTORY_EXPIRED

    /** There are organisations, but the query or the filters exclude all of them. */
    val showNoMatches: Boolean
        get() = !isLoading && organizations.isNotEmpty() && visibleOrganizations.isEmpty()
}
