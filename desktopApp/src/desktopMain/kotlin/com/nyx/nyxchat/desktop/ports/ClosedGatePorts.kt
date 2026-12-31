package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.data.transfer.ErasedNoticeFiles
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.domain.security.PresenceAlarm
import com.nyx.nyxchat.domain.security.PresenceClock
import com.nyx.nyxchat.domain.security.PresenceNow
import com.nyx.nyxchat.domain.security.PresenceReminder
import com.nyx.nyxchat.domain.security.PresenceState
import com.nyx.nyxchat.domain.security.PresenceStateStore
import com.nyx.nyxchat.domain.security.UNKNOWN_BOOT
import com.nyx.nyxchat.domain.transfer.OldInstallProbe
import com.nyx.nyxchat.domain.transfer.WipeMarker
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NoOldInstall @Inject constructor() : OldInstallProbe {
    override suspend fun hasOldData(): Boolean = false
}

@Singleton
class NoWipeMarker @Inject constructor() : WipeMarker {
    override suspend fun isSet(): Boolean = false

    override suspend fun set() = Unit

    override suspend fun clear() = Unit
}

@Singleton
class DesktopErasedNotice @Inject constructor(dirs: DesktopAppDirs) : ErasedNoticeFiles({ dirs.root })

/** The presence check stays off on desktop: it has no state, no alarm and nothing to post. */
@Singleton
class PresenceOff @Inject constructor() : PresenceStateStore, PresenceAlarm, PresenceReminder {
    override fun current(): PresenceState? = null

    override fun save(state: PresenceState, durable: Boolean): Boolean = false

    override fun arm(triggerAtElapsedMs: Long) = Unit

    override fun cancel() = Unit

    override fun post() = Unit
}

@Singleton
class SystemPresenceClock @Inject constructor() : PresenceClock {
    override fun now(): PresenceNow = PresenceNow(elapsedMs = System.nanoTime() / 1_000_000, boot = UNKNOWN_BOOT, wallMs = System.currentTimeMillis())
}
