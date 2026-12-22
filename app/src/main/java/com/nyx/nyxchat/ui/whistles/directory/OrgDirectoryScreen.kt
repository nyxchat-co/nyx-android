package com.nyx.nyxchat.ui.whistles.directory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.OrgListItem
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import com.nyx.nyxchat.ui.whistles.components.WhistleFilterChip
import com.nyx.nyxchat.ui.whistles.directoryMessageRes
import java.text.Collator
import java.util.Locale

/**
 * The signed organisation directory, where a source picks who to whistle to.
 *
 * Everything on this screen — the search box and the filters — runs against the list already on
 * the device. No query, no filter and no tap ever tells the mediator which organisation the
 * source is looking at (`docs/protocols/whistles.md`, "Signed directory").
 */
@Composable
fun OrgDirectoryScreen(viewModel: OrgDirectoryViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    OrgDirectoryContent(
        state = state,
        onBackClick = viewModel::onBackClicked,
        onSearchQueryChange = viewModel::onSearchQueryChanged,
        filterActions = DirectoryFilterActions(
            onKindToggle = viewModel::onKindToggled,
            onAllKindsClick = viewModel::onAllKindsSelected,
            onTopicToggle = viewModel::onTopicToggled,
            onLanguageToggle = viewModel::onLanguageToggled,
            onCountryToggle = viewModel::onCountryToggled,
            onClearClick = viewModel::onSheetFiltersCleared,
        ),
        onRefresh = viewModel::onRefresh,
        onRetryClick = viewModel::onRetry,
        onOrganizationClick = viewModel::onOrganizationClicked,
    )
}

/**
 * Stateless body of [OrgDirectoryScreen].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrgDirectoryContent(
    state: OrgDirectoryUiState,
    onBackClick: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    filterActions: DirectoryFilterActions,
    onRefresh: () -> Unit,
    onRetryClick: () -> Unit,
    onOrganizationClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding(),
    ) {
        DirectoryHeader(onBackClick = onBackClick, canPick = !state.showEmptyDirectory)

        if (!state.showEmptyDirectory) {
            DirectorySearchField(
                query = state.searchQuery,
                onQueryChange = onSearchQueryChange,
            )
        }

        var showFilters by rememberSaveable { mutableStateOf(false) }

        if (state.facets.kinds.isNotEmpty() || state.facets.hasSheetFacets) {
            KindChips(
                facets = state.facets,
                selection = state.selection,
                actions = filterActions,
                onFiltersClick = { showFilters = true },
            )
        }

        if (showFilters) {
            FiltersSheet(
                facets = state.facets,
                selection = state.selection,
                actions = filterActions,
                onDismiss = { showFilters = false },
            )
        }

        DirectoryBanner(state = state, onRetryClick = onRetryClick)

        PullToRefreshBox(
            isRefreshing = state.isRefreshing || state.isLoading,
            onRefresh = onRefresh,
            modifier = Modifier.weight(1f),
        ) {
            when {
                state.isLoading -> DirectoryPlaceholder()
                state.showFullScreenError -> DirectoryError(state = state, onRetryClick = onRetryClick)
                state.showEmptyDirectory -> DirectoryEmpty()
                state.showNoMatches -> DirectoryNoMatches(state = state)
                else -> OrganizationList(
                    organizations = state.visibleOrganizations,
                    onOrganizationClick = onOrganizationClick,
                )
            }
        }
    }
}

/** Back and title. */
@Composable
private fun DirectoryHeader(
    onBackClick: () -> Unit,
    canPick: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall)
            .padding(top = Dimensions.spacingSmall),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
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

            Text(
                text = stringResource(R.string.whistles_directory_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
        }

        if (canPick) {
            Text(
                text = stringResource(R.string.whistles_directory_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
                modifier = Modifier.padding(
                    start = Dimensions.listItemSpacing,
                    end = Dimensions.listItemSpacing,
                    bottom = Dimensions.spacingSmall,
                ),
            )
        }
    }
}

@Composable
internal fun DirectorySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchLabel = stringResource(R.string.whistles_directory_search_hint)

    // The query names an organisation the user is considering whistling to, so it gets the same
    // treatment as the composers: NoPersonalizedLearning plus `autoCorrectEnabled = false`. See
    // MessageField in StartWhistleScreen for exactly how far this goes.
    NoPersonalizedLearning {
        GlassTextField(
            value = query,
            onValueChange = onQueryChange,
            label = searchLabel,
            modifier = modifier.padding(
                horizontal = Dimensions.contentPaddingHorizontal,
                vertical = Dimensions.spacingSmall,
            ),
            fieldModifier = Modifier.testTag(NyxTestTags.ORG_DIRECTORY_SEARCH),
            leadingIcon = NyxIcons.Search,
            singleLine = true,
            keyboardOptions = ComposerKeyboard.searchKeyboardOptions(),
            keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
        )
    }
}

/** What the filter chips and the Filters sheet can ask the ViewModel to do. */
class DirectoryFilterActions(
    val onKindToggle: (String) -> Unit,
    val onAllKindsClick: () -> Unit,
    val onTopicToggle: (String) -> Unit,
    val onLanguageToggle: (String) -> Unit,
    val onCountryToggle: (String) -> Unit,
    val onClearClick: () -> Unit,
)

/**
 * The kind filter, with the Filters button in front when the directory has more facets to offer.
 * "All" is a chip rather than a separate control so the row reads as one set of choices; it is
 * selected exactly when no kind is.
 */
@Composable
private fun KindChips(
    facets: OrgFacets,
    selection: OrgFilterSelection,
    actions: DirectoryFilterActions,
    onFiltersClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Dimensions.contentPaddingHorizontal),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.chipSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (facets.hasSheetFacets) {
            item(key = FILTERS_KEY) {
                WhistleFilterChip(
                    label = if (selection.sheetCount == 0) {
                        stringResource(R.string.whistles_filters_button)
                    } else {
                        stringResource(R.string.whistles_filters_button_count, selection.sheetCount)
                    },
                    selected = selection.sheetCount > 0,
                    onSelectedChange = { onFiltersClick() },
                )
            }
        }

        if (facets.kinds.isNotEmpty()) {
            item(key = ALL_KINDS_KEY) {
                WhistleFilterChip(
                    label = stringResource(R.string.whistles_filter_all_kinds),
                    selected = selection.kinds.isEmpty(),
                    // Tapping it while it is already on is a no-op rather than a toggle: there is
                    // no meaningful "no kinds at all" state to switch into.
                    onSelectedChange = { actions.onAllKindsClick() },
                )
            }
        }

        items(items = facets.kinds, key = { it.key }) { kind ->
            WhistleFilterChip(
                label = stringResource(requireNotNull(kindLabelRes(kind.key))),
                selected = kind.key in selection.kinds,
                onSelectedChange = { actions.onKindToggle(kind.key) },
            )
        }
    }
}

/** Topics, language and country, each shown only when the directory offers it. */
@Composable
private fun FiltersSheet(
    facets: OrgFacets,
    selection: OrgFilterSelection,
    actions: DirectoryFilterActions,
    onDismiss: () -> Unit,
) {
    BottomSheetModal(
        title = stringResource(R.string.whistles_filters_title),
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge)) {
            FacetSection(
                title = stringResource(R.string.whistles_filters_topics),
                options = facets.topics,
                selected = selection.topics,
                onToggle = actions.onTopicToggle,
            ) { key -> stringResource(requireNotNull(topicLabelRes(key))) }

            FacetSection(
                title = stringResource(R.string.whistles_filters_language),
                options = facets.languages,
                selected = selection.languages,
                onToggle = actions.onLanguageToggle,
                sortByLabel = true,
            ) { key -> languageDisplayName(key) }

            FacetSection(
                title = stringResource(R.string.whistles_filters_country),
                options = facets.countries,
                selected = selection.countries,
                onToggle = actions.onCountryToggle,
                sortByLabel = true,
            ) { key -> countryDisplayName(key) }

            if (selection.sheetCount > 0) {
                FlatButton(
                    text = stringResource(R.string.whistles_filters_clear),
                    onClick = actions.onClearClick,
                    size = ButtonSize.Small,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FacetSection(
    title: String,
    options: List<FacetOption>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    sortByLabel: Boolean = false,
    label: @Composable (String) -> String,
) {
    if (options.isEmpty()) return

    val labelled = options.map { it to label(it.key) }
    val shown = if (sortByLabel) {
        val collator = Collator.getInstance(LocalResources.current.configuration.locales[0])
        labelled.sortedWith { a, b -> collator.compare(a.second, b.second) }
    } else {
        labelled
    }

    Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimensions.chipSpacing)) {
            shown.forEach { (option, name) ->
                WhistleFilterChip(
                    label = stringResource(R.string.whistles_filter_option_count, name, option.count),
                    selected = option.key in selected,
                    onSelectedChange = { onToggle(option.key) },
                )
            }
        }
    }
}

/**
 * A language tag as its name in the reader's locale.
 *
 * Resolved from `LocalResources` rather than `Locale.getDefault()` so it re-resolves when the
 * user changes the app language, which does not recreate the Activity (see `navigation.md`).
 */
@Composable
internal fun languageDisplayName(tag: String): String {
    val locale = LocalResources.current.configuration.locales[0]
    return remember(tag, locale) {
        val display = Locale.forLanguageTag(tag).getDisplayLanguage(locale)
        display.ifBlank { tag.uppercase(locale) }
            .replaceFirstChar { char -> char.titlecase(locale) }
    }
}

/**
 * A country code as its name in the reader's locale.
 *
 * Resolved from `LocalResources` for the same reason as [languageDisplayName].
 */
@Composable
internal fun countryDisplayName(code: String): String {
    val locale = LocalResources.current.configuration.locales[0]
    return remember(code, locale) {
        Locale("", code).getDisplayCountry(locale).ifBlank { code }
    }
}

/**
 * The strip between the filters and the list.
 *
 * A rejected signature keeps its own wording, because "you seem to be offline" would bury the one
 * failure that says the directory could not be trusted.
 */
@Composable
private fun DirectoryBanner(
    state: OrgDirectoryUiState,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.showErrorBanner) return
    val error = state.error ?: return

    WhistleBanner(
        message = if (state.showOfflineHint) {
            stringResource(R.string.whistles_directory_offline_hint)
        } else {
            stringResource(error.directoryMessageRes())
        },
        modifier = modifier,
        action = if (error.isRetryable) {
            {
                WhistleBannerAction(
                    label = stringResource(R.string.error_action_retry),
                    onClick = onRetryClick,
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun OrganizationList(
    organizations: List<OrgListItemUi>,
    onOrganizationClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(NyxTestTags.ORG_DIRECTORY_LIST),
        contentPadding = PaddingValues(
            horizontal = Dimensions.contentPaddingHorizontal,
            vertical = Dimensions.spacingSmall,
        ),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        items(items = organizations, key = { it.id }) { organization ->
            OrgListItem(
                name = organization.name,
                description = organization.description,
                logoUrl = organization.logoUrl,
                verified = organization.verified,
                active = organization.active,
                onClick = { onOrganizationClick(organization.id) },
                responseTimeHint = organization.responseTimeHint,
            )
        }
    }
}

/** Nothing to show yet; the pull indicator is the only sign of loading. Scrollable so it stays pullable. */
@Composable
private fun DirectoryPlaceholder(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()))
}

/**
 * Scrollable so the pull gesture still reaches [PullToRefreshBox] when there is no list under it.
 */
@Composable
private fun DirectoryError(
    state: OrgDirectoryUiState,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val error = state.error ?: return

    ErrorState(
        title = stringResource(R.string.error_state_orgs_title),
        message = stringResource(error.directoryMessageRes()),
        onRetry = onRetryClick.takeIf { error.isRetryable },
        modifier = modifier,
    )
}

/** Nobody takes whistles: the screen says what a whistle is instead, with nothing to search or pick. */
@Composable
private fun DirectoryEmpty(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(Dimensions.paddingXLarge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        NyxIcon(
            glyph = NyxIcons.BellSchoolOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = stringResource(R.string.whistles_directory_empty),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.whistles_directory_empty_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.whistles_directory_empty_about),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SUPPORTING_ALPHA),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Dimensions.spacingMedium),
        )
    }
}

/**
 * Separate from [DirectoryEmpty]: "nobody is listed" and "your filters exclude everyone" look the
 * same on screen and mean entirely different things.
 */
@Composable
private fun DirectoryNoMatches(
    state: OrgDirectoryUiState,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(Dimensions.paddingXLarge),
        contentAlignment = Alignment.TopCenter,
    ) {
        Text(
            text = if (state.hasSearchQuery) {
                stringResource(R.string.whistles_directory_no_matches, state.searchQuery.trim())
            } else {
                stringResource(R.string.whistles_directory_no_matches_filters)
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
            textAlign = TextAlign.Center,
        )
    }
}

private const val FILTERS_KEY = "filters"
private const val ALL_KINDS_KEY = "all_kinds"
