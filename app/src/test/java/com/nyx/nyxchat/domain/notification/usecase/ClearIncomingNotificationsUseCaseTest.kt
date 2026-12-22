package com.nyx.nyxchat.domain.notification.usecase

import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

/**
 * Pins that clearing removes the notifications themselves, not only the memory of their alerts, and
 * only those of the kinds asked for (`docs/protocols/push.md`, "What a woken app does").
 */
class ClearIncomingNotificationsUseCaseTest {

    private val clearer: IncomingNotificationsClearer = mock()

    @Test
    fun `should take the notifications of the given kinds out of the shade`() {
        // When
        ClearIncomingNotificationsUseCase(clearer)(setOf(NotificationKind.WHISTLE))

        // Then
        verify(clearer).clearIncoming(setOf(NotificationKind.WHISTLE))
        verify(clearer, never()).forgetAlerts()
    }
}
