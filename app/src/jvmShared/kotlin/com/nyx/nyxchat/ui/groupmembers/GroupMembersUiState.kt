package com.nyx.nyxchat.ui.groupmembers

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.search.SearchText

/**
 * One person the user can invite to a group.
 *
 * Candidates come from existing DIRECT conversations: a group invite travels over the pairwise
 * channel we already share with someone, so anyone we have never chatted with is unreachable.
 *
 * @property displayName The name the user sees: the nickname when there is one. It stays on this phone.
 * @property ownName The name the person chose. The invite is filed under it, and it becomes the member's name when their accept carries none.
 * @property pairwiseDid The other participant's DID in our one-to-one conversation. This is the
 *   address the invite is sent to, and it doubles as the selection key.
 */
@Immutable
data class MemberCandidate(
    val conversationId: String,
    val pairwiseDid: String,
    val displayName: String,
    val ownName: String,
    val avatarUrl: String?,
    val avatar: AvatarRef? = null,
    /** Our DID in that chat, the one the invite leaves from. */
    val ourDid: String? = null,
)

/** This chat's person as someone to invite, or null: only an active one-to-one chat with a reachable peer can carry an invite. */
internal fun Conversation.toCandidateOrNull(): MemberCandidate? {
    if (type != ConversationType.DIRECT || status != ConversationStatus.ACTIVE) return null
    val other = getOtherParticipant() ?: return null
    if (other.userId.isBlank()) return null
    return MemberCandidate(
        conversationId = id,
        pairwiseDid = other.userId,
        displayName = displayName,
        ownName = other.displayName,
        avatarUrl = other.avatarUrl,
        avatar = avatarRef,
        ourDid = participants.firstOrNull { it.isCurrentUser }?.userId,
    )
}

/** Those whose name, ours or their own, holds [query]; all of them for a blank one. */
internal fun List<MemberCandidate>.matching(query: String): List<MemberCandidate> {
    if (query.isBlank()) return this
    val matches = SearchText.matcherFor(query)
    return filter { matches(it.displayName) || matches(it.ownName) }
}

/**
 * State for the group member picker.
 *
 * Four render paths: loading, the candidate list, the empty state (no one to invite), and the
 * load-failure state.
 */
@Immutable
data class GroupMembersUiState(
    val groupId: String = "",
    val isLoading: Boolean = true,
    val loadFailed: Boolean = false,
    val candidates: List<MemberCandidate> = emptyList(),
    val searchQuery: String = "",
    val selectedDids: Set<String> = emptySet(),
    /**
     * Pairwise DIDs that have an invite of ours to this group still waiting for an answer.
     *
     * They stay in the list but cannot be picked — hiding someone the user is scrolling for
     * reads as a missing contact rather than as "already handled".
     */
    val invitedDids: Set<String> = emptySet(),
    /**
     * Pairwise DIDs of the contacts we know are current members of this group. Like [invitedDids]
     * they stay in the list but cannot be picked. A member who left is not here, and can be
     * invited again.
     */
    val memberDids: Set<String> = emptySet(),
    /**
     * Pairwise DIDs of the contacts the group's creator removed, whom only the creator may invite
     * back. Empty on the creator's own device. They stay in the list but cannot be picked.
     */
    val removedDids: Set<String> = emptySet(),
    val isInviting: Boolean = false,
    /** DIDs whose invite failed on the last attempt. They stay selected so a retry is one tap. */
    val failedDids: Set<String> = emptySet(),
    /** True when every invite in the last attempt failed, so nothing reached the group. */
    val allInvitesFailed: Boolean = false,
    /** Why the last attempt stopped before its end, for the window: the banner that says it lies under the panel's blur. */
    @StringRes val stoppedBecause: Int? = null,
    /** A new group with another's members: only our contacts among them can be invited, and the picker says so. */
    val contactsOnly: Boolean = false,
) {
    /** Candidates matching the current search query. */
    val visibleCandidates: List<MemberCandidate>
        get() = candidates.matching(searchQuery)

    val selectedCount: Int
        get() = selectedDids.size

    val hasSelection: Boolean
        get() = selectedDids.isNotEmpty()

    /** No DIRECT conversations at all — there is nobody who could be invited. */
    val showEmptyState: Boolean
        get() = !isLoading && !loadFailed && candidates.isEmpty()

    /** There are candidates, but the search query excludes all of them. */
    val showNoMatches: Boolean
        get() = !isLoading && !loadFailed && candidates.isNotEmpty() && visibleCandidates.isEmpty()

    val canInvite: Boolean
        get() = hasSelection && !isInviting

    /** True when this person already has an invite for the group waiting; picking them sends it again. */
    fun isAlreadyInvited(pairwiseDid: String): Boolean = pairwiseDid in invitedDids

    /** True when this person is a current member of the group and cannot be picked. */
    fun isAlreadyInGroup(pairwiseDid: String): Boolean = pairwiseDid in memberDids

    /** True when the group's creator removed this person, and only the creator may invite them back. */
    fun isRemovedByCreator(pairwiseDid: String): Boolean = pairwiseDid in removedDids

    /** True when this person can be selected for an invite. */
    fun isPickable(pairwiseDid: String): Boolean = !isAlreadyInGroup(pairwiseDid) && !isRemovedByCreator(pairwiseDid)

    /** Names of the people whose invite failed, in list order, for the partial-failure message. */
    val failedNames: List<String>
        get() = candidates.filter { it.pairwiseDid in failedDids }.map { it.displayName }
}
