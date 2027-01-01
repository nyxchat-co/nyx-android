package com.nyx.nyxchat.ui.groupmembers

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.CenteredProgress
import com.nyx.nyxchat.ui.components.ChatSearchField
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.Explanation
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.groupmembers.components.SelectableMemberRow
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * Group member picker.
 *
 * Reached right after a group is created, and again from the group chat header via "Add members".
 * Lists the people the user already has a one-to-one chat with — the only people a group invite
 * can reach — and fans invites out to everyone selected.
 */
@Composable
fun GroupMembersScreen(viewModel: GroupMembersViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    GroupMembersContent(
        state = state,
        onBackClick = viewModel::onBackClicked,
        onSearchQueryChange = viewModel::onSearchQueryChanged,
        onCandidateToggle = viewModel::onCandidateToggled,
        onInviteClick = viewModel::onInviteClicked,
        onSkipClick = viewModel::onSkipClicked,
        onRetryClick = viewModel::onRetryLoad,
    )
}

/**
 * Stateless body of [GroupMembersScreen].
 */
@Composable
fun GroupMembersContent(
    state: GroupMembersUiState,
    onBackClick: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCandidateToggle: (String) -> Unit,
    onInviteClick: () -> Unit,
    onSkipClick: () -> Unit,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalModalLook.current.isWindow) {
        GroupMembersWindow(state, onBackClick, onSearchQueryChange, onCandidateToggle, onInviteClick, onSkipClick, onRetryClick)
        return
    }
    FloatingBottomAction(
        modifier = modifier.background(MaterialTheme.colorScheme.background),
        button = { buttonModifier ->
            InviteButtons(
                state = state,
                onInviteClick = onInviteClick,
                onSkipClick = onSkipClick,
                modifier = buttonModifier,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            PickerHeader(onBackClick = onBackClick)

            Text(
                text = stringResource(if (state.contactsOnly) R.string.group_members_picker_contacts_only else R.string.group_members_picker_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                modifier = Modifier.padding(
                    horizontal = Dimensions.contentPaddingHorizontal,
                    vertical = Dimensions.spacingSmall,
                ),
            )

            MemberSearchField(
                query = state.searchQuery,
                onQueryChange = onSearchQueryChange,
            )

            InviteFailure(state)

            Box(modifier = Modifier.weight(1f)) {
                when {
                    state.isLoading -> CenteredProgress(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
                    state.loadFailed -> LoadFailedState(onRetryClick = onRetryClick)
                    state.showEmptyState -> EmptyState()
                    state.showNoMatches -> NoMatchesState(query = state.searchQuery)
                    else -> CandidateList(
                        state = state,
                        onCandidateToggle = onCandidateToggle,
                        modifier = Modifier.fillMaxSize(),
                        bottomClearance = buttonHeight,
                    )
                }
            }
        }
    }
}

/** The picker as a panel over the group's chat in a desktop window. */
@Composable
private fun GroupMembersWindow(
    state: GroupMembersUiState,
    onBackClick: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCandidateToggle: (String) -> Unit,
    onInviteClick: () -> Unit,
    onSkipClick: () -> Unit,
    onRetryClick: () -> Unit,
) {
    BottomSheetModal(
        title = stringResource(R.string.group_members_picker_title),
        onDismiss = onBackClick,
        scrollable = false,
        windowWidth = WINDOW_WIDTH,
    ) {
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Explanation(stringResource(if (state.contactsOnly) R.string.group_members_picker_contacts_only else R.string.group_members_picker_subtitle))
            when {
                state.isLoading -> Box(Modifier.fillMaxWidth().height(LIST_HEIGHT / 2)) {
                    CenteredProgress(NyxTheme.colors.content)
                }
                state.loadFailed -> LoadFailedState(onRetryClick = onRetryClick, modifier = Modifier.fillMaxWidth().height(LIST_HEIGHT))
                state.showEmptyState -> {
                    Explanation(stringResource(R.string.group_members_picker_empty_title))
                    Explanation(stringResource(R.string.group_members_picker_empty_subtitle))
                }
                else -> {
                    ChatSearchField(state.searchQuery, onSearchQueryChange, Modifier.padding(horizontal = 8.dp))
                    if (state.showNoMatches) {
                        Explanation(stringResource(R.string.group_members_picker_no_matches, state.searchQuery))
                    } else {
                        CandidateList(
                            state = state,
                            onCandidateToggle = onCandidateToggle,
                            modifier = Modifier.weight(1f, fill = false).heightIn(max = LIST_HEIGHT),
                            bottomClearance = 0.dp,
                        )
                    }
                }
            }
        }
        InviteFailure(state, stoppedBecause = state.stoppedBecause)
        WindowActions(Modifier.padding(start = 8.dp, top = 20.dp, end = 8.dp)) {
            FlatButton(
                text = stringResource(R.string.group_members_picker_skip),
                onClick = onSkipClick,
                enabled = !state.isInviting,
                size = ButtonSize.Window,
            )
            GlassButton(
                text = inviteLabel(state),
                onClick = onInviteClick,
                enabled = state.canInvite,
                size = ButtonSize.Window,
                icon = null,
            )
        }
    }
}

@Composable
private fun inviteLabel(state: GroupMembersUiState): String = if (state.hasSelection) {
    pluralStringResource(R.plurals.group_members_picker_invite_count, state.selectedCount, state.selectedCount)
} else {
    stringResource(R.string.group_members_picker_invite)
}

/**
 * Back button plus the screen title.
 */
@Composable
private fun PickerHeader(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = Dimensions.spacingSmall,
                vertical = Dimensions.spacingSmall,
            ),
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
            text = stringResource(R.string.group_members_picker_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/**
 * Search input for narrowing the candidate list.
 */
@Composable
private fun MemberSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboardController = LocalSoftwareKeyboardController.current

    GlassTextField(
        value = query,
        onValueChange = onQueryChange,
        label = stringResource(R.string.group_members_picker_search_placeholder),
        modifier = modifier.padding(
            horizontal = Dimensions.contentPaddingHorizontal,
            vertical = Dimensions.spacingSmall,
        ),
        leadingIcon = NyxIcons.Search,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
    )
}

@Composable
private fun CandidateList(
    state: GroupMembersUiState,
    onCandidateToggle: (String) -> Unit,
    bottomClearance: Dp,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = Dimensions.spacingSmall, bottom = Dimensions.spacingSmall + bottomClearance),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
    ) {
        items(
            items = state.visibleCandidates,
            key = { it.pairwiseDid },
        ) { candidate ->
            SelectableMemberRow(
                name = candidate.displayName,
                seed = candidate.conversationId,
                isSelected = candidate.pairwiseDid in state.selectedDids,
                onToggle = { onCandidateToggle(candidate.pairwiseDid) },
                avatarUrl = candidate.avatarUrl,
                avatar = candidate.avatar,
                inviteFailed = candidate.pairwiseDid in state.failedDids,
                alreadyInvited = state.isAlreadyInvited(candidate.pairwiseDid),
                alreadyInGroup = state.isAlreadyInGroup(candidate.pairwiseDid),
                removedByCreator = state.isRemovedByCreator(candidate.pairwiseDid),
            )
        }
    }
}

@Composable
private fun LoadFailedState(
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ErrorState(
        title = stringResource(R.string.error_state_chats_title),
        message = stringResource(R.string.error_state_body_device),
        onRetry = onRetryClick,
        modifier = modifier,
    )
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Dimensions.paddingXLarge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium, Alignment.CenterVertically),
    ) {
        Text(
            text = stringResource(R.string.group_members_picker_empty_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.group_members_picker_empty_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NoMatchesState(
    query: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(Dimensions.paddingXLarge),
        contentAlignment = Alignment.TopCenter,
    ) {
        Text(
            text = stringResource(R.string.group_members_picker_no_matches, query),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
        )
    }
}

/** What stopped the last invites, above the list so it is never under the buttons. */
@Composable
private fun InviteFailure(state: GroupMembersUiState, @StringRes stoppedBecause: Int? = null) {
    val failed = when {
        state.allInvitesFailed -> stringResource(R.string.group_members_picker_all_failed)
        state.failedDids.isNotEmpty() -> stringResource(
            R.string.group_members_picker_partial_failure,
            state.failedNames.joinToString(separator = ", "),
        )
        else -> null
    }
    val why = stoppedBecause?.let { stringResource(it) }
    listOfNotNull(failed, why).joinToString("\n").takeIf { it.isNotEmpty() }?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = NyxTheme.colors.errorText,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall),
        )
    }
}

/** Invite, and Skip under it. */
@Composable
private fun InviteButtons(
    state: GroupMembersUiState,
    onInviteClick: () -> Unit,
    onSkipClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap)) {
        GlassButton(
            text = inviteLabel(state),
            onClick = onInviteClick,
            enabled = state.canInvite,
            fillMaxWidth = true,
            icon = null,
            size = ButtonSize.Medium,
            fitOneLine = true,
        )
        FlatButton(
            text = stringResource(R.string.group_members_picker_skip),
            onClick = onSkipClick,
            enabled = !state.isInviting,
            fillMaxWidth = true,
            size = ButtonSize.Medium,
            fitOneLine = true,
        )
    }
}

private val WINDOW_WIDTH = 440.dp
private val LIST_HEIGHT = 260.dp
