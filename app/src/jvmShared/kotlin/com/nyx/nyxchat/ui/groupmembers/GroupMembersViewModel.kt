package com.nyx.nyxchat.ui.groupmembers

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.usecase.GetGroupInviteStandingUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupMembersUseCase
import com.nyx.nyxchat.domain.group.usecase.SendGroupInviteUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.GroupInviteStanding
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * ViewModel for the group member picker.
 *
 * Lists the people the user already has a one-to-one chat with, lets them pick several, and fans
 * an invite out to each. One failing invite does not abort the others: the failures are reported
 * per person and stay selected so a retry only re-sends those.
 */
@HiltViewModel
class GroupMembersViewModel @Inject constructor(
    private val getConversationsUseCase: GetConversationsUseCase,
    private val getGroupInviteStandingUseCase: GetGroupInviteStandingUseCase,
    private val sendGroupInviteUseCase: SendGroupInviteUseCase,
    private val getGroupMembersUseCase: GetGroupMembersUseCase,
    private val navigationHandler: NavigationHandler,
    private val notifier: InAppNotifier,
    private val savedStateHandle: SavedStateHandle,
    private val spacing: ChatSpacing,
    @ApplicationScope private val appScope: CoroutineScope,
) : BaseViewModel() {

    companion object {
        private const val TAG = "GroupMembersViewModel"
        const val ARG_GROUP_ID = "groupId"
        private const val KEY_SEARCH_QUERY = "group_members_search_query"

        @VisibleForTesting
        internal const val KEY_SELECTED_DIDS = "group_members_selected_dids"
    }

    private val groupId: String = savedStateHandle.get<String>(ARG_GROUP_ID).orEmpty()

    /** For a new group with another's members: that group, whose members we have a chat with start out picked. */
    private val sameMembersAs: String? = savedStateHandle.get<String>(Destinations.SAME_MEMBERS_ARG)

    /** Live collection of the conversation list; cancelled and replaced on every retry. */
    private var candidatesJob: Job? = null

    private val _uiState = MutableStateFlow(
        GroupMembersUiState(
            groupId = groupId,
            searchQuery = savedStateHandle.get<String>(KEY_SEARCH_QUERY).orEmpty(),
            contactsOnly = sameMembersAs != null,
            selectedDids = savedStateHandle.get<ArrayList<String>>(KEY_SELECTED_DIDS)?.toSet().orEmpty(),
        ),
    )
    val uiState: StateFlow<GroupMembersUiState> = _uiState.asStateFlow()

    init {
        loadCandidates()
    }

    /**
     * Observes the conversation list and keeps the invitable DIRECT chats in state.
     *
     * The conversation flow is backed by Room and never completes, so the collector is held in
     * [candidatesJob] and cancelled before relaunching — otherwise every retry would stack one
     * more live collection on top of the last.
     */
    private fun loadCandidates() {
        candidatesJob?.cancel()
        _uiState.update { it.copy(isLoading = true, loadFailed = false) }

        candidatesJob = viewModelScope.launch {
            try {
                refreshInviteStanding()
                val startsWith = chatsToStartWith()
                collectCandidates(startsWith)
            } catch (e: CancellationException) {
                // Expected when a retry supersedes this collection.
                throw e
            } catch (throwable: Throwable) {
                handleError(throwable, showGlobalBanner = false)
                _uiState.update { it.copy(isLoading = false, loadFailed = true) }
            }
        }
    }

    /**
     * Loads who is already in the group, who already has an invite waiting, and who the group's
     * creator removed.
     *
     * A failure here only costs those hints, so the lookup degrades to nobody marked rather than
     * failing the whole screen. The repository still refuses to invite back a member the creator
     * removed when anybody else asks.
     */
    private suspend fun refreshInviteStanding() {
        val standing = try {
            getGroupInviteStandingUseCase(groupId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: the failure may carry identifiers
            Logger.w(TAG, "Could not load where the contacts stand in the group: ${e.javaClass.simpleName}")
            GroupInviteStanding()
        }
        _uiState.update {
            it.copy(
                invitedDids = standing.invitedPairwiseDids,
                memberDids = standing.memberPairwiseDids,
                removedDids = standing.removedPairwiseDids,
            )
        }
    }

    /**
     * Our chats with the members of [sameMembersAs], picked once: empty for any other picker, and after the selection was
     * made, so that somebody the person unpicked stays unpicked.
     */
    private suspend fun chatsToStartWith(): Set<String> {
        val from = sameMembersAs ?: return emptySet()
        if (savedStateHandle.contains(KEY_SELECTED_DIDS)) return emptySet()
        return try {
            getGroupMembersUseCase(from).first().mapNotNullTo(mutableSetOf()) { it.chatId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only, as above: the person picks by hand
            Logger.w(TAG, "Could not load the members to start with: ${e.javaClass.simpleName}")
            emptySet()
        }
    }

    private suspend fun collectCandidates(startsWith: Set<String>) {
        var toPick = startsWith
        getConversationsUseCase()
            .catch { throwable ->
                Logger.w(TAG, "Failed to load conversations for the member picker: ${throwable.javaClass.simpleName}")
                _uiState.update { it.copy(isLoading = false, loadFailed = true) }
            }
            .collect { conversations ->
                val candidates = conversations.mapNotNull { it.toCandidateOrNull() }
                val picked = candidates.filter { it.conversationId in toPick }.map { it.pairwiseDid }
                if (picked.isNotEmpty()) {
                    toPick = emptySet()
                    savedStateHandle[KEY_SELECTED_DIDS] = ArrayList(picked)
                }
                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        loadFailed = false,
                        candidates = candidates,
                        // Drop selections whose conversation disappeared while we were away,
                        // anyone who has since been invited from another device, anyone we know
                        // is already in the group, and anyone only the creator may invite back.
                        selectedDids = (state.selectedDids + picked)
                            .intersect(candidates.mapTo(mutableSetOf()) { it.pairwiseDid })
                            .filter { state.isPickable(it) }
                            .toSet(),
                    )
                }
            }
    }

    fun onSearchQueryChanged(query: String) {
        savedStateHandle[KEY_SEARCH_QUERY] = query
        _uiState.update { it.copy(searchQuery = query) }
    }

    /**
     * Adds or removes a person from the selection.
     */
    fun onCandidateToggled(pairwiseDid: String) {
        if (!_uiState.value.isPickable(pairwiseDid)) return
        val updated = with(_uiState.value.selectedDids) {
            if (contains(pairwiseDid)) minus(pairwiseDid) else plus(pairwiseDid)
        }
        savedStateHandle[KEY_SELECTED_DIDS] = ArrayList(updated)
        _uiState.update { state ->
            state.copy(
                selectedDids = updated,
                // A fresh toggle clears the previous attempt's failure banner.
                failedDids = state.failedDids - pairwiseDid,
                allInvitesFailed = false,
                stoppedBecause = null,
            )
        }
    }

    /**
     * Sends one invite per selected person.
     *
     * Every invite is attempted even if earlier ones fail. When all of them land the picker is
     * replaced by the group chat; otherwise we stay put so the failures are readable and
     * retryable.
     */
    fun onInviteClicked() {
        val state = _uiState.value
        val selected = state.candidates.filter { it.pairwiseDid in state.selectedDids }
        if (selected.isEmpty() || state.isInviting) return

        _uiState.update {
            it.copy(isInviting = true, failedDids = emptySet(), allInvitesFailed = false, stoppedBecause = null)
        }

        launchWithErrorHandling {
            // The application scope: at Maximum the invites are a gap apart, and leaving the screen must not cut them off
            val round = appScope.async { invite(selected) }.await()
            val (failed, tooSoon) = round.failed to round.tooSoon
            round.stop?.let(::showBanner)
            val stoppedBecause = round.stop?.messageResId

            val invited = selected.map { it.pairwiseDid }.filterNot { it in failed || it in tooSoon }
            if (round.sentByMain) notifier.show(R.string.group_invite_sent_by_main_device, NoticeTone.Success)

            if (failed.isEmpty() && invited.isEmpty()) {
                _uiState.update { it.copy(isInviting = false, selectedDids = emptySet()) }
                savedStateHandle[KEY_SELECTED_DIDS] = ArrayList<String>()
            } else if (failed.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isInviting = false,
                        selectedDids = emptySet(),
                        invitedDids = it.invitedDids + invited,
                    )
                }
                savedStateHandle[KEY_SELECTED_DIDS] = ArrayList<String>()
                openGroupChat()
            } else {
                savedStateHandle[KEY_SELECTED_DIDS] = ArrayList(failed)
                _uiState.update {
                    it.copy(
                        isInviting = false,
                        // Keep only the failures selected so "Invite" retries exactly those.
                        selectedDids = failed,
                        failedDids = failed,
                        allInvitesFailed = failed.size == selected.size - tooSoon.size,
                        invitedDids = it.invitedDids + invited,
                        stoppedBecause = stoppedBecause,
                    )
                }
            }
        }
    }

    /** What became of one round of invites; [stop] is what kept every one after it from going too. */
    private class Round(val failed: Set<String>, val tooSoon: Set<String>, val sentByMain: Boolean, val stop: AppError.ActionFailed?)

    private suspend fun invite(selected: List<MemberCandidate>): Round {
        val failed = mutableSetOf<String>()
        // Invites sent again less than a minute ago, or to a member already: nothing went out, and nothing failed
        val tooSoon = mutableSetOf<String>()
        var sentByMain = false
        var stop: AppError.ActionFailed? = null
        // At Maximum the invites go a gap apart, so all of them are stored first: an app that closes meanwhile loses none
        if (spacing.isMaximum && selected.size > 1) sendGroupInviteUseCase.queue(groupId, selected.map { it.pairwiseDid to it.ownName })
        val ran = mutableSetOf<String>()
        spacing.inTurn(selected, { it.ourDid }, stopped = { stop != null }) { candidate ->
            ran += candidate.pairwiseDid
            // A cancellation ends the fan-out; it is not a failed invite
            val result = try {
                sendGroupInviteUseCase(
                    groupId = groupId,
                    contactPairwiseDid = candidate.pairwiseDid,
                    contactName = candidate.ownName,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            if (result.exceptionOrNull().let { it is GroupFailure.ResendTooSoon || it is GroupFailure.AlreadyMember }) {
                tooSoon += candidate.pairwiseDid
            } else if (result.exceptionOrNull() is GroupFailure.DoneOnMainDevice) {
                sentByMain = true
            } else if (result.isFailure) {
                // The name is relationship metadata; the failure itself is what we log.
                Logger.w(TAG, "Group invite failed for one member: ${result.exceptionOrNull()?.javaClass?.simpleName}")
                failed += candidate.pairwiseDid
                stop = result.exceptionOrNull()?.let(::stopOf)
            }
        }
        // None of the others can go either, and the person is told why rather than left to read it from the failed marks
        if (stop != null) failed += selected.map { it.pairwiseDid }.filterNot { it in ran }
        return Round(failed, tooSoon, sentByMain, stop)
    }

    /** What the banner says when [failure] stops every invite after it too, or null when the next one can still go. */
    private fun stopOf(failure: Throwable): AppError.ActionFailed? = when (failure) {
        is GroupFailure.SocketNotConnected -> RequireConnectionUseCase.needsConnection()
        is GroupFailure.MainDeviceAway -> AppError.ActionFailed(message = "The main device did not answer", messageResId = R.string.word_code_error_main_device)
        is GroupFailure.MainDeviceOutdated -> AppError.ActionFailed(message = "The main device is too old", messageResId = R.string.main_device_outdated)
        is GroupFailure.InviteOnMainDevice -> AppError.ActionFailed(message = "Only the main device invites at Maximum", messageResId = R.string.group_invite_from_main_device)
        is GroupFailure.DeviceClocksDiffer -> AppError.ActionFailed(message = "The clocks of the devices differ", messageResId = R.string.device_clocks_differ)
        else -> null
    }

    /**
     * Leaves the picker for the group chat without inviting anyone else.
     */
    fun onSkipClicked() {
        openGroupChat()
    }

    fun onBackClicked() {
        navigationHandler.navigateUp()
    }

    fun onRetryLoad() {
        loadCandidates()
    }

    /**
     * Opens the group chat and drops the picker from the back stack — backing out of the chat
     * should not land the user in the picker again.
     */
    private fun openGroupChat() {
        if (groupId.isBlank()) {
            navigationHandler.navigateUp()
            return
        }
        navigationHandler.navigate(Destinations.chatRoute(groupId)) {
            popUpTo(Destinations.GROUP_MEMBERS_ROUTE) { inclusive = true }
            launchSingleTop = true
        }
    }
}
