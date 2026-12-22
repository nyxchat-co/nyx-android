package com.nyx.nyxchat.domain.notification

import kotlinx.coroutines.flow.Flow

/**
 * Raises the system's notification permission dialog (POST_NOTIFICATIONS, API 33+), with no Nyx
 * screen in front of it (`docs/protocols/push.md`, "Registration"), and reports what the user allowed there.
 * Only an activity can show it, so the UI layer implements this: `NotificationPermissionRequester`,
 * bound in `di/NotificationModule`.
 */
interface NotificationPermissionPrompter {
    /**
     * One element each time the user allows notifications in the dialog. The push registration
     * registers message wakes only while they can show, and the dialog is usually still open
     * when the first connection after the PIN brings it up to date, so `WebSocketInitializer` brings
     * it up to date again on each grant.
     */
    val grants: Flow<Unit>

    /** Shows the dialog the next time the app's activity is started. */
    fun requestNotificationPermission()
}
