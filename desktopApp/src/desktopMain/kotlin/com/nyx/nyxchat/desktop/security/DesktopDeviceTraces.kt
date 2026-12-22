package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.security.DeviceTraces
import javax.inject.Inject

/** The duress erase's traces on a computer: the notifications of the tray. No app data can be cleared by the system here, so [clearAppData] says so. */
class DesktopDeviceTraces @Inject constructor(private val notifications: IncomingNotificationsClearer) : DeviceTraces {
    override fun clear() = notifications.clearIncoming()

    override fun clearAppData(): Boolean = false
}
