package com.nyx.nyxchat.domain.notification.model

/**
 * What Android lets the app show, as Settings needs it (`docs/protocols/push.md`, "Registration").
 *
 * @property notificationsEnabled the user allows Nyx's notifications: the runtime permission is
 *   granted where it exists (API 33+) and the app's notifications are not blocked.
 * @property fullScreenIntentBlocked the app asks for full-screen intents, for the call ring, and
 *   Android does not let it use them (API 34+), so Settings offers the system screen that allows it.
 * @property lockScreenCallsBlocked the phone is an OPPO, OnePlus or Realme one, whose system lowers the ring below
 *   what the full-screen intent needs, and Nyx may not display over other apps, the permission that opens the
 *   call screen over the lock screen anyway, or a ring was hidden there.
 * @property ringHidden the phone kept a ring off its lock screen, so its own notification switches for Nyx are what to turn on.
 * @property onColorOs the phone runs ColorOS, which stops a swiped-away app unless its "Auto launch" switch is on.
 */
data class NotificationAccess(
    val notificationsEnabled: Boolean,
    val fullScreenIntentBlocked: Boolean,
    val lockScreenCallsBlocked: Boolean = false,
    val ringHidden: Boolean = false,
    val onColorOs: Boolean = false,
)
