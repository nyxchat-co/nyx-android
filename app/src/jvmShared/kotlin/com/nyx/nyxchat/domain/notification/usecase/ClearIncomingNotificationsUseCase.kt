package com.nyx.nyxchat.domain.notification.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import javax.inject.Inject

/**
 * Takes the notifications of the given kinds out of the shade (`docs/protocols/push.md`, "What a woken app does").
 * Each stays until the user opens the list that shows it, so the chat list runs this for "New chat
 * message" and "New connection" each time it is on screen, and the Whistles tab for "New whistle
 * message". A logout runs it for every kind, so the account's notifications go with it. The app
 * lock does not run it (R7).
 */
class ClearIncomingNotificationsUseCase
@Inject
constructor(
    private val clearer: IncomingNotificationsClearer,
) : SyncUseCase<Set<NotificationKind>, Unit> {
    override fun invoke(params: Set<NotificationKind>) = clearer.clearIncoming(params)
}
