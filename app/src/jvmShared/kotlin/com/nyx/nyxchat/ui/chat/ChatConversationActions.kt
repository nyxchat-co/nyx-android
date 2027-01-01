package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.usecase.SetChatTimerUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationMutedUseCase
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupMembersUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupSendersUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupsWeWereRemovedFromUseCase
import com.nyx.nyxchat.domain.group.usecase.LeaveGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.ObserveGroupAdminUseCase
import com.nyx.nyxchat.domain.group.usecase.RemoveGroupMemberUseCase
import com.nyx.nyxchat.domain.group.usecase.RenameGroupUseCase
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.MuteDuration
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetGroupPictureUseCase
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.NewConversationRoutes
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the chat's header, members sheet and overflow menu do to the conversation: open the sheets
 * and the confirmations, mute, delete, close a whistle, leave a group, remove a member, set the
 * disappearing-messages timer, and follow who is in the group.
 */
internal class ChatConversationActions(
    private val chat: ChatSession,
    private val search: InChatSearch,
    private val navigationHandler: NavigationHandler,
    private val deleteConversationUseCase: DeleteConversationUseCase,
    private val setConversationMutedUseCase: SetConversationMutedUseCase,
    private val closeWhistleUseCase: CloseWhistleUseCase,
    private val leaveGroupUseCase: LeaveGroupUseCase,
    private val removeGroupMemberUseCase: RemoveGroupMemberUseCase,
    private val renameGroupUseCase: RenameGroupUseCase,
    private val setGroupPictureUseCase: SetGroupPictureUseCase,
    private val getGroupMembersUseCase: GetGroupMembersUseCase,
    private val getGroupSendersUseCase: GetGroupSendersUseCase,
    private val observeGroupAdminUseCase: ObserveGroupAdminUseCase,
    private val getGroupsWeWereRemovedFromUseCase: GetGroupsWeWereRemovedFromUseCase,
    private val observeChatSetupUseCase: ObserveChatSetupUseCase,
    private val profilePictures: ProfilePictureRepository,
    private val setChatTimerUseCase: SetChatTimerUseCase,
    private val globalModalManager: GlobalModalManager,
    private val newConversationRoutes: NewConversationRoutes,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Observes the group's member list, and every member it has listed for naming senders.
     *
     * Started for every conversation: the member table is empty for one-to-one chats, so there is
     * no need to wait for the conversation type to load before subscribing.
     */
    fun observeGroupMembers() {
        chat.scope.launch {
            getGroupMembersUseCase(chat.conversationId)
                .catch { throwable ->
                    Logger.w(TAG, "Group member stream failed: ${throwable.javaClass.simpleName}")
                    emit(emptyList())
                }
                .collect { members ->
                    chat.state.update { it.copy(groupMembers = members) }
                }
        }
        chat.scope.launch {
            getGroupSendersUseCase(chat.conversationId)
                .catch { throwable ->
                    Logger.w(TAG, "Group sender stream failed: ${throwable.javaClass.simpleName}")
                    emit(emptyList())
                }
                .collect { senders ->
                    chat.state.update { it.copy(groupSenders = senders) }
                }
        }
        chat.scope.launch {
            profilePictures.observeOwn()
                .catch { throwable ->
                    Logger.w(TAG, "Own picture stream failed: ${throwable.javaClass.simpleName}")
                    emit(null)
                }
                .collect { picture ->
                    chat.state.update { it.copy(ownPicture = picture) }
                }
        }
        // Who may remove a member, and why a closed group closed (`docs/protocols/groups.md`, "Leaving and removal"). Both
        // say no for a one-to-one chat, which has no member rows.
        chat.scope.launch {
            observeGroupAdminUseCase(chat.conversationId)
                .catch { throwable ->
                    Logger.w(TAG, "Group admin stream failed: ${throwable.javaClass.simpleName}")
                    emit(GroupAdmin())
                }
                .collect { admin ->
                    chat.state.update { it.copy(groupAdmin = admin) }
                }
        }
        observeChatSetup()
        chat.scope.launch {
            getGroupsWeWereRemovedFromUseCase()
                .map { groupIds -> chat.conversationId in groupIds }
                .distinctUntilChanged()
                .catch { throwable ->
                    Logger.w(TAG, "Removed group stream failed: ${throwable.javaClass.simpleName}")
                    emit(false)
                }
                .collect { removed ->
                    chat.state.update { it.copy(wasRemovedFromGroup = removed) }
                }
        }
    }

    /**
     * Follows why this linked device cannot write in the chat yet. The first reading is the opening of the chat, which explains a chat
     * that is not set up here until the person has closed an offer of it once; nothing comes up by itself after that.
     */
    private fun observeChatSetup() {
        chat.scope.launch {
            var isOpening = true
            observeChatSetupUseCase(chat.conversationId)
                .catch { throwable ->
                    // What was last read stays: the source itself answers a failed read with a closed composer
                    Logger.w(TAG, "Chat setup stream failed: ${throwable.javaClass.simpleName}")
                }
                .collect { setup ->
                    val offered = setup != null && readSetup(otherwise = false) { observeChatSetupUseCase.offersAsk() }
                    chat.state.update {
                        it.copy(chatSetup = setup, chatSetupOffered = offered, showChatSetup = it.showChatSetup && setup != null && setup != ChatSetup.SETTING_UP)
                    }
                    if (!isOpening) return@collect
                    isOpening = false
                    // A chat that waits for a mailbox is only explained where it can be asked for: elsewhere there is nothing to say yes to
                    val explains = setup == ChatSetup.NOT_SET_UP || (setup == ChatSetup.BEING_SET_UP && offered)
                    if (explains && !readSetup(otherwise = true) { observeChatSetupUseCase.isExplained(chat.conversationId) }) {
                        chat.state.update { if (it.hasSheetUp) it else it.copy(showChatSetup = true) }
                    }
                }
        }
    }

    private suspend fun readSetup(otherwise: Boolean, read: suspend () -> Boolean): Boolean = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The chat setup was not read: ${e.javaClass.simpleName}")
        otherwise
    }

    /** The menu's "Use on this device": the word on what it costs opens in place of the menu, every time. */
    fun onChatSetupRequested() {
        chat.state.update { it.copy(showChatMenu = false, showChatSetup = it.canAskForChat) }
    }

    /**
     * The word is closed, by either answer or without one. One that offered the chat does not come up by itself again; one that could
     * only explain does, so that the offer is seen once it can be made.
     */
    fun onChatSetupClosed() {
        val offered = chat.state.value.chatSetupOffered
        chat.state.update { it.copy(showChatSetup = false) }
        if (offered) chat.launchWithErrorHandling { observeChatSetupUseCase.explained(chat.conversationId) }
    }

    /** Yes. An ask that cannot be made now says so; one that is made goes on when the screen is left. */
    fun onChatSetupAccepted() {
        onChatSetupClosed()
        chat.launchWithErrorHandling {
            if (!observeChatSetupUseCase.ask(chat.conversationId)) chat.showMessage(R.string.error_needs_connection)
        }
    }

    /**
     * Tapping the header opens the member list — group chats only.
     */
    fun onHeaderClicked() {
        if (!chat.state.value.isGroup) return
        chat.state.update { it.copy(showMembersSheet = true) }
    }

    fun onMembersSheetDismissed() {
        chat.state.update { it.copy(showMembersSheet = false) }
    }

    /**
     * "Add members" from the member sheet — the same picker the group-creation flow uses.
     */
    fun onAddMembersClicked() {
        chat.state.update { it.copy(showMembersSheet = false) }
        // Nobody can be invited into a group we left; the sheet does not offer it either
        if (chat.conversationId.isBlank() || chat.state.value.isGroupLeft) return
        navigationHandler.navigate(Destinations.groupMembersRoute(chat.conversationId)) {
            launchSingleTop = true
        }
    }

    /**
     * "New group with the same members", from the member sheet of a group that has no admin: a new group of ours, whose dialog
     * opens with this one's name and then offers our own contacts among its members. Nothing goes to the old group.
     */
    fun onNewGroupWithSameMembers() {
        val name = chat.state.value.conversation?.name.orEmpty()
        chat.state.update { it.copy(showMembersSheet = false) }
        if (chat.conversationId.isBlank() || !chat.state.value.groupAdmin.isGone) return
        chat.launchWithErrorHandling { newConversationRoutes.newGroup(name, sameMembersAs = chat.conversationId) }
    }

    /**
     * "More options" raises the same sheet a long-press on the chat list gives, so mute and
     * delete are reachable from inside the conversation too. It stays closed until the
     * conversation has loaded — the sheet renders that conversation's name and mute state.
     */
    fun onMoreOptions() {
        if (chat.state.value.conversation == null) return
        chat.state.update { it.copy(showChatMenu = true) }
    }

    fun onChatMenuDismissed() {
        chat.state.update { it.copy(showChatMenu = false) }
    }

    /**
     * CHAT is a no-op here: the sheet is being shown from inside the very chat it would open.
     */
    fun onChatMenuActionClicked(action: ChatMenuAction) {
        when (action) {
            ChatMenuAction.MUTE -> {
                chat.state.update { it.copy(showChatMenu = false, showMuteSheet = true) }
                return
            }
            ChatMenuAction.UNMUTE -> setMutedUntil(null)
            ChatMenuAction.DELETE -> {
                chat.state.update {
                    it.copy(showChatMenu = false, showDeleteConfirmation = true)
                }
                return
            }
            ChatMenuAction.SEARCH -> search.onSearchStarted()
            ChatMenuAction.CHAT -> Unit
        }
        onChatMenuDismissed()
    }

    /** The menu's "Media, links and files": the menu closes and the conversation's media screen opens. */
    fun onMediaClicked() {
        if (chat.conversationId.isBlank()) return
        chat.state.update { it.copy(showChatMenu = false) }
        navigationHandler.navigate(Destinations.conversationMediaRoute(chat.conversationId)) {
            launchSingleTop = true
        }
    }

    /** The menu's "Disappearing messages": the choice opens in place of the menu. */
    fun onTimerSheetRequested() {
        chat.state.update { it.copy(showChatMenu = false, showTimerSheet = it.canSetTimer) }
    }

    fun onTimerSheetDismissed() {
        chat.state.update { it.copy(showTimerSheet = false) }
    }

    /**
     * A choice in the timer sheet: [secs] seconds, 0 for off. The change is stored with its line in
     * the chat and goes to the other side from the control outbox, which keeps it until it is
     * confirmed.
     */
    fun onTimerOptionChosen(secs: Int) {
        chat.state.update { it.copy(showTimerSheet = false) }
        if (chat.conversationId.isBlank()) return
        chat.launchWithErrorHandling {
            setChatTimerUseCase(chat.conversationId, secs)
        }
    }

    /** The composer's "View once" switch. */
    fun onViewOnceChanged(viewOnce: Boolean) {
        chat.state.update { it.copy(viewOnce = viewOnce && it.viewOnceOffered) }
    }

    /**
     * "Close whistle" from the overflow menu.
     *
     * The menu closes first and the confirmation replaces it, so the two sheets never stack.
     */
    fun onCloseWhistleClicked() {
        if (!chat.state.value.canCloseWhistle) return
        chat.state.update { it.copy(showChatMenu = false, showCloseWhistleConfirmation = true) }
    }

    fun onCloseWhistleDismissed() {
        chat.state.update { it.copy(showCloseWhistleConfirmation = false) }
    }

    /**
     * Sends `whistle-close` and marks the conversation CLOSED.
     *
     * The user stays in the conversation rather than being navigated out: the history is the
     * point of closing rather than deleting, and the CLOSED banner is what tells them it worked.
     * The toast is the acknowledgement; the banner is the state.
     *
     * A failure is announced too. Silently leaving the whistle open would let a source believe
     * they had ended contact when they had not — the one misunderstanding this feature cannot
     * afford.
     */
    fun onCloseWhistleConfirmed() {
        chat.state.update { it.copy(showCloseWhistleConfirmation = false) }

        if (chat.conversationId.isBlank() || !chat.state.value.isWhistle) return

        chat.launchWithErrorHandling {
            chat.state.update { it.copy(isClosingWhistle = true) }

            when (val result = closeWhistleUseCase(chat.conversationId)) {
                is Result.Success -> {
                    chat.state.update { it.copy(isClosingWhistle = false) }
                    chat.showMessage(R.string.whistles_closed_toast)
                }
                is Result.Error -> {
                    Logger.w(TAG, "Failed to close the whistle")
                    chat.state.update { it.copy(isClosingWhistle = false) }
                    chat.showMessage(R.string.whistles_error_close_failed)
                }
                Result.Loading -> chat.state.update { it.copy(isClosingWhistle = true) }
            }
        }
    }

    /**
     * "Leave group" from the overflow menu.
     *
     * The menu closes first and the confirmation replaces it, so the two sheets never stack.
     */
    fun onLeaveGroupClicked() {
        if (!chat.state.value.canLeaveGroup) return
        chat.state.update { it.copy(showChatMenu = false, showLeaveGroupConfirmation = true) }
    }

    fun onLeaveGroupDismissed() {
        chat.state.update { it.copy(showLeaveGroupConfirmation = false, chosenSuccessorDid = null) }
    }

    /** The admin's leave sheet: [memberGroupDid] takes over. */
    fun onSuccessorChosen(memberGroupDid: String) {
        chat.state.update { it.copy(chosenSuccessorDid = memberGroupDid) }
    }

    /**
     * Leaves the group: the conversation becomes CLOSED and the other members are told.
     *
     * The user stays in the conversation, as after closing a whistle: the history is why leaving
     * is not deleting, and the banner that replaces the composer is what tells them it worked.
     * The toast is the acknowledgement. A failure is announced too, so nobody believes they left
     * a group that still delivers to them.
     */
    fun onLeaveGroupConfirmed() {
        // Read before the sheet closes: what it showed as picked is what leaves
        val asAdmin = chat.state.value.leaveAsAdmin
        chat.state.update { it.copy(showLeaveGroupConfirmation = false, chosenSuccessorDid = null) }
        if (asAdmin is LeaveAsAdmin.OnMainDevice) return

        if (chat.conversationId.isBlank() || !chat.state.value.canLeaveGroup) return

        chat.launchWithErrorHandling {
            chat.state.update { it.copy(isLeavingGroup = true) }
            val result = leaveGroupUseCase(chat.conversationId, (asAdmin as? LeaveAsAdmin.Choose)?.chosen)
            chat.state.update { it.copy(isLeavingGroup = false) }
            if (result.isSuccess) {
                chat.showMessage(R.string.group_left_toast)
            } else {
                Logger.w(TAG, "Failed to leave the group")
                chat.showMessage(R.string.group_leave_failed)
            }
        }
    }

    /**
     * The remove action of a member in the member sheet (`docs/protocols/groups.md`, "Leaving and removal"): the sheet closes
     * and the confirmation, naming the member, replaces it, so the two never stack. Only a member
     * the screen offers to remove gets that far.
     */
    fun onRemoveMemberClicked(memberGroupDid: String) {
        val member = chat.state.value.members.firstOrNull { it.groupDid == memberGroupDid && it.canRemove } ?: return
        chat.state.update { it.copy(showMembersSheet = false, memberPendingRemoval = member) }
    }

    fun onRemoveMemberDismissed() {
        chat.state.update { it.copy(memberPendingRemoval = null) }
    }

    /**
     * Removes the member the confirmation named: their row becomes a removed member's, and every
     * member, them included, is told. The toast is the acknowledgement; a failure is announced
     * too, so nobody believes a member is gone who still receives the group.
     */
    fun onRemoveMemberConfirmed() {
        val member = chat.state.value.memberPendingRemoval
        chat.state.update { it.copy(memberPendingRemoval = null) }

        if (member == null || chat.conversationId.isBlank() || !chat.state.value.canRemoveMembers) return

        chat.launchWithErrorHandling {
            chat.state.update { it.copy(isRemovingMember = true) }
            val result = removeGroupMemberUseCase(chat.conversationId, member.groupDid)
            chat.state.update { it.copy(isRemovingMember = false) }
            if (result.isSuccess) {
                chat.showMessage(R.string.group_removed_toast)
            } else {
                Logger.w(TAG, "Failed to remove a group member")
                chat.showMessage(R.string.group_remove_failed)
            }
        }
    }

    /** The creator's new name for the group, from the member sheet: stored and sent, and shown at once through the conversation. */
    fun onRenameGroup(name: String) {
        if (chat.conversationId.isBlank() || !chat.state.value.canRenameGroup) return

        chat.launchWithErrorHandling {
            renameGroupUseCase(chat.conversationId, name)
        }
    }

    /** The creator's photo for the group's picture, or null to take the picture away: stored and sent, and shown at once through the conversation. */
    fun onGroupPictureChosen(uri: String?) {
        if (chat.conversationId.isBlank() || !chat.state.value.canRenameGroup) return

        chat.launchWithErrorHandling {
            if (!setGroupPictureUseCase(chat.conversationId, uri) && uri != null) chat.showMessage(R.string.settings_profile_picture_failed)
        }
    }

    fun onMuteSheetDismissed() {
        chat.state.update { it.copy(showMuteSheet = false) }
    }

    /** A choice in the mute sheet: the chat is muted for [duration] from now. */
    fun onMuteChosen(duration: MuteDuration) {
        chat.state.update { it.copy(showMuteSheet = false) }
        setMutedUntil(duration.until(clock()))
    }

    private fun setMutedUntil(mutedUntil: Long?) {
        if (chat.conversationId.isBlank()) return

        chat.launchWithErrorHandling {
            when (val result = setConversationMutedUseCase(chat.conversationId, mutedUntil)) {
                is SetConversationMutedUseCase.Result.Success ->
                    Logger.d(TAG, "Conversation mute state updated")
                is SetConversationMutedUseCase.Result.Error -> {
                    Logger.w(TAG, "Failed to update mute state: ${result.errorType}")
                    chat.showMessage(R.string.error_conversation_update_failed)
                }
            }
        }
    }

    fun onDeleteConfirmationDismissed() {
        chat.state.update { it.copy(showDeleteConfirmation = false, chosenSuccessorDid = null) }
    }

    fun onDeleteUnreachableDismissed() {
        chat.state.update { it.copy(showDeleteUnreachable = false) }
    }

    /** Whether this screen is deleting its own conversation, which then ends the screen by itself. */
    @Volatile
    private var deleting = false

    /**
     * The conversation vanished while the chat was on screen, because the other side deleted it:
     * the screen has nothing to show, so it closes with a short line. Our own delete closes it
     * itself, and so does the media screen if it stands in front of the chat.
     */
    fun onConversationGone() {
        if (deleting) return
        chat.showMessage(R.string.chat_no_longer_available)
        // The media screen of the chat may be on top of it: both go
        navigationHandler.popUpTo(Destinations.CHAT_ROUTE_WITH_MESSAGE, inclusive = true)
    }

    /**
     * Deleting the conversation we are looking at leaves nothing to show, so a successful delete
     * navigates back to the list. A failure keeps the user here rather than dropping them out of
     * a chat that still exists. A whistle whose organisation cannot be reached for [alsoOnOtherSide]
     * deletes nothing and offers a retry, or a delete on this phone only.
     */
    fun onDeleteConfirmed(alsoOnOtherSide: Boolean) {
        // Who takes over a group we are the admin of, as the dialog showed it
        val successor = (chat.state.value.leaveAsAdmin as? LeaveAsAdmin.Choose)?.chosen
        chat.state.update { it.copy(showChatMenu = false, showDeleteConfirmation = false, showDeleteUnreachable = false, chosenSuccessorDid = null) }

        if (chat.conversationId.isBlank()) return

        chat.launchWithErrorHandling {
            deleting = true
            when (val result = deleteConversationUseCase(chat.conversationId, forEveryone = alsoOnOtherSide, successor = successor)) {
                is DeleteConversationUseCase.Result.Success -> navigationHandler.navigateUp()
                is DeleteConversationUseCase.Result.Asked -> {
                    globalModalManager.showDeleteAsked(result.name)
                    navigationHandler.navigateUp()
                }
                is DeleteConversationUseCase.Result.Unreachable -> {
                    deleting = false
                    chat.state.update { it.copy(showDeleteUnreachable = true) }
                }
                is DeleteConversationUseCase.Result.AdminOnMainDevice -> {
                    deleting = false
                    chat.showMessage(R.string.group_leave_on_main)
                }
                is DeleteConversationUseCase.Result.Error -> {
                    deleting = false
                    Logger.w(TAG, "Failed to delete conversation: ${result.errorType}")
                    chat.showMessage(R.string.error_conversation_delete_failed)
                }
            }
        }
    }
}
