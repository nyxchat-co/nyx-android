package com.nyx.nyxchat.ui

import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import javax.inject.Inject

/**
 * Where the four choices of the new-conversation sheet lead. The Chats tab and the Whistles tab
 * open the same sheet, so both view models hand its choices to one of these instead of each
 * keeping a copy.
 *
 * Every screen is single-top, so a double tap opens it once. Not a singleton: the guard of
 * [openNoteToSelf] belongs to the view model that holds the instance.
 */
class NewConversationRoutes @Inject constructor(
    private val navigationHandler: NavigationHandler,
    private val globalModalManager: GlobalModalManager,
    private val openNoteToSelfUseCase: OpenNoteToSelfUseCase,
    private val paywall: PaywallGate,
) {
    /** Whether a call of [openNoteToSelf] is still creating or finding the conversation. Main thread only. */
    private var isOpeningNote = false

    fun newContact() {
        navigationHandler.navigate(Destinations.NEW_CONTACT) { launchSingleTop = true }
    }

    /**
     * Hands off to the app-wide create-group modal, which navigates to the member picker once the group
     * exists, or opens the paywall when the mediator asks for a subscription and this account has none.
     *
     * With [sameMembersAs], a group of ours, the dialog opens with [name] and offers our own contacts among
     * that group's members, already picked. The old group is told nothing.
     */
    suspend fun newGroup(name: String = "", sameMembersAs: String? = null) {
        if (paywall.blocks(PaywallReason.GROUP)) return
        globalModalManager.showCreateGroupModal(name, sameMembersAs)
    }

    /** The organisation directory, where a whistle starts. */
    fun newWhistle() {
        navigationHandler.navigate(Destinations.ORG_DIRECTORY) { launchSingleTop = true }
    }

    /**
     * Opens the note to self, creating its conversation the first time. A call while the first
     * one is still being answered is ignored. A failure to create it opens nothing and is thrown
     * to the caller.
     *
     * A hidden note opens only once [askCode] runs the action it is given, which it does for the
     * right secret code and never otherwise. The chat stays hidden from the lists.
     *
     * [openChat] takes the id of the note and opens it; the default is the plain chat route, and
     * "Share to" hands in its own, which gives the chat the share too.
     */
    suspend fun openNoteToSelf(
        askCode: (onRight: () -> Unit) -> Unit,
        openChat: (conversationId: String) -> Unit = { id -> navigationHandler.navigate(Destinations.chatRoute(id)) { launchSingleTop = true } },
    ) {
        if (isOpeningNote) return
        isOpeningNote = true
        try {
            val note = openNoteToSelfUseCase()
            val open = { openChat(note.id) }
            if (note.isHidden) askCode(open) else open()
        } finally {
            isOpeningNote = false
        }
    }
}
