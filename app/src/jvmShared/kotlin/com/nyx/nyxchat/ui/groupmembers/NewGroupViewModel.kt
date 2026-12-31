package com.nyx.nyxchat.ui.groupmembers

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import javax.inject.Inject

/**
 * Who a desktop window's new-group dialog can invite: the people the member picker lists, so no hidden chat.
 *
 * It keeps none of them. The dialog is drawn over the whole window, whose view models outlive a lock.
 */
@HiltViewModel
class NewGroupViewModel @Inject constructor(
    private val getConversations: GetConversationsUseCase,
    private val roots: RootAccess,
) : ViewModel() {

    /** False while the main device is at Maximum, where a linked device invites nobody. */
    val invitesOffered: Boolean get() = !roots.refusedHere(LinkItems.OP_INVITE_GROUP)

    /** Null once the chats cannot be read, as after the lock. */
    val candidates: Flow<List<MemberCandidate>?> = flow { emitAll(getConversations()) }
        .map<List<Conversation>, List<MemberCandidate>?> { chats -> chats.mapNotNull { it.toCandidateOrNull() } }
        .catch { Logger.w(TAG, "Chats not loaded for a new group: ${it.javaClass.simpleName}") }
        .onCompletion { cause -> if (cause == null) emit(null) }

    private companion object {
        const val TAG = "NewGroupViewModel"
    }
}
