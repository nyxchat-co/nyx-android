package com.nyx.nyxchat.ui.whistles.directory

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.search.SearchText
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.usecase.ObserveOrgDirectoryUseCase
import com.nyx.nyxchat.domain.whistle.usecase.RefreshOrgDirectoryUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.whistles.WhistleError
import com.nyx.nyxchat.ui.whistles.collectDirectory
import com.nyx.nyxchat.ui.whistles.toWhistleError
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.Collator
import javax.inject.Inject

/**
 * The organisation directory a source picks from before opening a whistle.
 *
 * Two independent inputs feed the screen: the verified document streamed out of the repository,
 * and the search-and-filter state the user drives. They are combined here so the list the screen
 * draws is always the intersection of the two.
 *
 * Nothing about the user is read on this path — no display name, no profile, no contact list.
 * `docs/protocols/whistles.md`, "Handshake messages" makes that a hard rule for the whole whistle flow.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class OrgDirectoryViewModel @Inject constructor(
    private val observeOrgDirectoryUseCase: ObserveOrgDirectoryUseCase,
    private val refreshOrgDirectoryUseCase: RefreshOrgDirectoryUseCase,
    private val navigationHandler: NavigationHandler,
) : BaseViewModel() {

    private val _uiState = MutableStateFlow(OrgDirectoryUiState())
    val uiState: StateFlow<OrgDirectoryUiState> = _uiState.asStateFlow()

    private val allOrganizations = MutableStateFlow<List<OrgListItemUi>>(emptyList())
    private val searchQuery = MutableStateFlow("")
    private val selection = MutableStateFlow(OrgFilterSelection())

    init {
        observeDirectory()
        setupFiltering()
        // First show revalidates without forcing: the repository's own throttle decides whether
        // that costs a request. Pull-to-refresh is the gesture that means "now, regardless".
        refresh(force = false)
    }

    private fun observeDirectory() {
        viewModelScope.launch {
            observeOrgDirectoryUseCase().collectDirectory(
                TAG,
                onFailure = { _uiState.update { it.copy(isLoading = false, error = WhistleError.GENERIC) } },
                onDirectory = ::onDirectory,
            )
        }
    }

    /**
     * A null document means nothing has verified yet, which is a loading state rather than an
     * empty directory — the two look identical on screen and mean opposite things.
     */
    private fun onDirectory(directory: OrgDirectory?) {
        if (directory == null) return

        // Paused organisations are worth a row beside one that answers, not a list of their own.
        val listed = if (directory.orgs.any { it.active }) directory.orgs else emptyList()
        val organizations = listed.map { it.toListItemUi() }
        allOrganizations.value = organizations

        val facets = organizations.facets()
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                organizations = organizations,
                facets = facets,
                // A document that verified clears whatever the previous attempt complained about.
                error = null,
            )
        }

        // A value that has left the directory must stop filtering, or the list silently narrows
        // to nothing against a chip the user can no longer see.
        selection.update { it.within(facets) }
    }

    private fun setupFiltering() {
        viewModelScope.launch {
            val debouncedQuery = searchQuery
                // A blank query is not typing, it is the initial state and the clear button, and
                // making either wait 300ms shows a "no matches" flash over a list that is fine.
                .debounce { query -> if (query.isBlank()) 0L else SEARCH_DEBOUNCE_DELAY }
                .distinctUntilChanged()

            combine(allOrganizations, debouncedQuery, selection) { organizations, query, chosen ->
                // Carries the selection this list was actually built from. Reading the StateFlow
                // again at collection time could publish a list filtered by one selection
                // alongside a different set of chips, if it changed in between.
                val collator = Collator.getInstance()
                val matchesText = SearchText.matcherFor(query)
                val visible = organizations
                    .filter { org -> (query.isBlank() || org.matchesQuery(matchesText)) && org.matches(chosen) }
                    .sortedWith(
                        compareByDescending<OrgListItemUi> { it.verified }
                            .thenComparator { a, b -> collator.compare(a.name, b.name) },
                    )
                visible to chosen
            }.collect { (visible, chosen) ->
                _uiState.update { it.copy(visibleOrganizations = visible, selection = chosen) }
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun onKindToggled(kind: String) {
        selection.update { it.copy(kinds = it.kinds.toggled(kind)) }
    }

    fun onAllKindsSelected() {
        selection.update { it.copy(kinds = emptySet()) }
    }

    fun onTopicToggled(topic: String) {
        selection.update { it.copy(topics = it.topics.toggled(topic)) }
    }

    fun onLanguageToggled(language: String) {
        selection.update { it.copy(languages = it.languages.toggled(language)) }
    }

    fun onCountryToggled(country: String) {
        selection.update { it.copy(countries = it.countries.toggled(country)) }
    }

    /** Clears what the Filters sheet holds and leaves the kind chips as they are. */
    fun onSheetFiltersCleared() {
        selection.update { it.copy(topics = emptySet(), languages = emptySet(), countries = emptySet()) }
    }

    fun onRefresh() {
        refresh(force = true)
    }

    fun onRetry() {
        refresh(force = true)
    }

    private fun refresh(force: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }

            when (val result = refreshOrgDirectoryUseCase(force)) {
                is Result.Success -> _uiState.update {
                    it.copy(isRefreshing = false, isLoading = false, error = null)
                }
                is Result.Error -> {
                    // Nothing identifying is logged: the throwable message is a transport or
                    // verification detail, and the organisations themselves never reach a log.
                    Logger.w(TAG, "Directory refresh failed")
                    _uiState.update { state ->
                        state.copy(
                            isRefreshing = false,
                            // The stream, not the refresh, decides whether there is a list. If
                            // one has already arrived the screen stays on it and the failure
                            // becomes a banner.
                            isLoading = false,
                            error = result.exception.toWhistleError(),
                        )
                    }
                }
                // The use case returns a settled Result; Loading is not a state it emits.
                Result.Loading -> _uiState.update { it.copy(isRefreshing = true) }
            }
        }
    }

    fun onOrganizationClicked(orgId: String) {
        if (orgId.isBlank()) return
        navigationHandler.navigate(Destinations.orgDetailRoute(orgId)) { launchSingleTop = true }
    }

    fun onBackClicked() {
        navigationHandler.navigateUp()
    }

    private companion object {
        const val TAG = "OrgDirectoryViewModel"
        const val SEARCH_DEBOUNCE_DELAY = 300L
    }
}

/** Name and description, matched by [SearchText]. Never sent anywhere. */
private fun OrgListItemUi.matchesQuery(matchesText: (String) -> Boolean): Boolean = matchesText(name) || matchesText(description)

private fun OrgListItemUi.matches(chosen: OrgFilterSelection): Boolean = (chosen.kinds.isEmpty() || kind in chosen.kinds) &&
    (chosen.topics.isEmpty() || topics.any { it in chosen.topics }) &&
    (chosen.languages.isEmpty() || languages.any { it in chosen.languages }) &&
    (chosen.countries.isEmpty() || countries.any { it in chosen.countries })

private fun Set<String>.toggled(key: String): Set<String> = if (key in this) this - key else this + key

private fun OrgFilterSelection.within(facets: OrgFacets): OrgFilterSelection = OrgFilterSelection(
    kinds = kinds.intersect(facets.kinds.map { it.key }.toSet()),
    topics = topics.intersect(facets.topics.map { it.key }.toSet()),
    languages = languages.intersect(facets.languages.map { it.key }.toSet()),
    countries = countries.intersect(facets.countries.map { it.key }.toSet()),
)

/**
 * The facets a directory of this size can usefully filter on. Kinds and topics the app has no
 * name for are left out: a chip it cannot label would be a bare key.
 */
internal fun List<OrgListItemUi>.facets(): OrgFacets {
    if (size < MIN_ORGS_FOR_FACETS) return OrgFacets()

    fun options(keys: List<String>?, valuesOf: (OrgListItemUi) -> List<String>): List<FacetOption> {
        val counts = flatMap(valuesOf).groupingBy { it }.eachCount()
        val ordered = keys?.filter { it in counts } ?: counts.keys.sorted()
        return ordered
            .map { FacetOption(it, counts.getValue(it)) }
            .takeIf { it.size >= MIN_VALUES_PER_FACET }
            .orEmpty()
    }

    return OrgFacets(
        kinds = options(KIND_KEYS) { listOf(it.kind) },
        topics = options(TOPIC_KEYS) { it.topics },
        languages = options(null) { it.languages },
        countries = options(null) { it.countries },
    )
}

internal const val MIN_ORGS_FOR_FACETS = 8
private const val MIN_VALUES_PER_FACET = 2
