package com.nyx.nyxchat.ui.main

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.conversation.usecase.CanOpenChatUseCase
import com.nyx.nyxchat.domain.conversation.usecase.FindUnreadChatUseCase
import com.nyx.nyxchat.domain.conversation.usecase.ObserveUnreadCountUseCase
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.KeepWakeHintsFreshUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Holds the state the bottom bar needs, which outlives any single tab, and what the signed-in shell
 * does when a tab is on screen.
 *
 * The unread badge lives here rather than in [com.nyx.nyxchat.ui.chats] because the bar keeps
 * showing the count while the user is on Whistles, Calls or Settings.
 */
@HiltViewModel
class MainViewModel @Inject constructor(
    observeUnreadCountUseCase: ObserveUnreadCountUseCase,
    private val clearIncomingNotifications: ClearIncomingNotificationsUseCase,
    keepWakeHintsFresh: KeepWakeHintsFreshUseCase,
    private val canOpen: CanOpenChatUseCase,
    private val findUnreadChat: FindUnreadChatUseCase,
    private val authStateManager: AuthenticationStateManager,
    private val calls: CallController,
) : BaseViewModel() {

    init {
        // Past the PIN: from here the push path learns which chats are muted, and the one chat there is
        keepWakeHintsFresh()
    }

    companion object {
        private const val TAG = "MainViewModel"
        private const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
    }

    /**
     * Unread messages across active, unmuted conversations.
     *
     * A failing database read collapses to 0 rather than an error banner: a wrong badge is a
     * cosmetic problem, and interrupting the whole shell over it would be worse than the bug.
     */
    val unreadCount: StateFlow<Int> = observeUnreadCountUseCase()
        .catch { throwable ->
            Logger.w(TAG, "Unread count stream failed", throwable)
            emit(0)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS),
            initialValue = 0,
        )

    /**
     * Returns once the app is not locked. A locked app's start runs this screen's effects before the
     * login screen replaces it, and a tap looked up then would be lost to the closed database.
     */
    suspend fun awaitUnlocked() {
        authStateManager.isLocked.first { !it }
    }

    /** The chat the generic "New message" is about; see [FindUnreadChatUseCase]. */
    suspend fun soleUnreadChat(): String? = findUnreadChat()

    /** Whether a notification tap may open the chat [id]; see [CanOpenChatUseCase]. */
    suspend fun canOpenChat(id: String): Boolean = canOpen(id)

    /**
     * [tab] is on screen past the PIN: the notifications of the kinds it lists have done their job
     * (`docs/protocols/push.md`, "What a woken app does"). The chat list shows chat messages and new contacts, and is
     * where the neutral "New message" leads; the Whistles tab shows whistle messages; the Calls tab shows
     * missed calls; Settings shows none. Called each time a tab is shown.
     */
    fun onTabShown(tab: BottomNavItem) {
        val kinds = when (tab) {
            BottomNavItem.CHATS -> setOf(NotificationKind.CHAT, NotificationKind.CONNECTION, NotificationKind.MESSAGE, NotificationKind.REACTION)
            BottomNavItem.WHISTLES -> setOf(NotificationKind.WHISTLE)
            BottomNavItem.CALLS -> return calls.clearMissedCall()
            BottomNavItem.SETTINGS -> return
        }
        clearIncomingNotifications(kinds)
    }
}
