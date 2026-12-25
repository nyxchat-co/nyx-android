package com.nyx.nyxchat.ui.main

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.conversation.usecase.CanOpenChatUseCase
import com.nyx.nyxchat.domain.conversation.usecase.ObserveUnreadCountUseCase
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.KeepWakeHintsFreshUseCase
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The badge is a read-only projection of the unread-count stream, so these tests cover the three
 * things that can go wrong with it: it never starts at a stale number, it follows the stream, and
 * a broken stream does not take the whole shell down with it. A tab on screen takes the
 * notifications of the kinds it lists out of the shade (`docs/protocols/push.md`, "What a woken app does"): the chat
 * list those of chat messages and connections, the Whistles tab those of whistle messages, the Calls tab the missed call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val observeUnreadCountUseCase: ObserveUnreadCountUseCase = mock()
    private val clearIncomingNotifications: ClearIncomingNotificationsUseCase = mock()
    private val keepWakeHintsFresh: KeepWakeHintsFreshUseCase = mock()
    private val canOpenChat: CanOpenChatUseCase = mock()
    private val authStateManager: AuthenticationStateManager = mock()
    private val calls: CallController = mock()

    @Test
    fun `should start at zero before the unread stream emits`() = runTest {
        // Given - a stream that never produces a value
        whenever(observeUnreadCountUseCase()).thenReturn(flow { })

        // When
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)
        advanceUntilIdle()

        // Then
        assertEquals(0, viewModel.unreadCount.value)
    }

    @Test
    fun `should expose the latest unread count while collected`() = runTest {
        // Given
        val source = MutableStateFlow(0)
        whenever(observeUnreadCountUseCase()).thenReturn(source)
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)

        // WhileSubscribed only runs the upstream while somebody is collecting
        val collector = launch { viewModel.unreadCount.collect { } }
        advanceUntilIdle()

        // When
        source.value = 7
        advanceUntilIdle()

        // Then
        assertEquals(7, viewModel.unreadCount.value)

        collector.cancel()
    }

    @Test
    fun `should fall back to zero when the unread stream fails`() = runTest {
        // Given - the database read blows up rather than emitting
        whenever(observeUnreadCountUseCase())
            .thenReturn(flow { throw IllegalStateException("database unavailable") })
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)

        val collector = launch { viewModel.unreadCount.collect { } }
        advanceUntilIdle()

        // Then - a wrong badge, not a crash
        assertEquals(0, viewModel.unreadCount.value)

        collector.cancel()
    }

    @Test
    fun `should surface the unread count once the stream emits`() = runTest {
        // Given
        whenever(observeUnreadCountUseCase()).thenReturn(flowOf(42))
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)

        // When
        val collector = launch { viewModel.unreadCount.collect { } }
        advanceUntilIdle()

        // Then
        assertEquals(42, viewModel.unreadCount.value)

        collector.cancel()
    }

    @Test
    fun `should clear the chat, connection, message and reaction notifications each time the chat list is shown`() = runTest {
        // Given
        whenever(observeUnreadCountUseCase()).thenReturn(flowOf(0))
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)
        verify(clearIncomingNotifications, never()).invoke(any())

        // When - the Chats tab is shown, then shown again after a conversation
        viewModel.onTabShown(BottomNavItem.CHATS)
        viewModel.onTabShown(BottomNavItem.CHATS)

        // Then - the whistle notification stays: the chat list shows no whistles
        verify(clearIncomingNotifications, times(2)).invoke(setOf(NotificationKind.CHAT, NotificationKind.CONNECTION, NotificationKind.MESSAGE, NotificationKind.REACTION))
        verify(clearIncomingNotifications, never()).invoke(setOf(NotificationKind.WHISTLE))
    }

    @Test
    fun `should clear the whistle notification when the Whistles tab is shown`() = runTest {
        // Given
        whenever(observeUnreadCountUseCase()).thenReturn(flowOf(0))
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)

        // When
        viewModel.onTabShown(BottomNavItem.WHISTLES)

        // Then - and only that one
        verify(clearIncomingNotifications).invoke(setOf(NotificationKind.WHISTLE))
        verify(clearIncomingNotifications, times(1)).invoke(any())
    }

    @Test
    fun `should take back the missed call when the Calls tab is shown, and nothing on Settings`() = runTest {
        // Given
        whenever(observeUnreadCountUseCase()).thenReturn(flowOf(0))
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)

        // When
        viewModel.onTabShown(BottomNavItem.SETTINGS)
        verify(calls, never()).clearMissedCall()
        viewModel.onTabShown(BottomNavItem.CALLS)

        // Then
        verify(calls).clearMissedCall()
        verify(clearIncomingNotifications, never()).invoke(any())
    }

    @Test
    fun `should hold a notification tap until the app is unlocked`() = runTest {
        // Given - a locked app, which this screen outlives for a moment
        val isLocked = MutableStateFlow(true)
        whenever(authStateManager.isLocked).thenReturn(isLocked)
        whenever(observeUnreadCountUseCase()).thenReturn(flow { })
        val viewModel = MainViewModel(observeUnreadCountUseCase, clearIncomingNotifications, keepWakeHintsFresh, canOpenChat, mock(), authStateManager, calls)

        // When
        val waiting = launch { viewModel.awaitUnlocked() }
        advanceUntilIdle()

        // Then
        assertEquals(true, waiting.isActive)
        isLocked.value = false
        advanceUntilIdle()
        assertEquals(true, waiting.isCompleted)
    }
}
