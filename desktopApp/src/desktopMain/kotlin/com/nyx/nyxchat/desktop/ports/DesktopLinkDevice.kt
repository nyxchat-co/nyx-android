package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.devices.LinkDevice
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DesktopLinkDevice @Inject constructor(private val dirs: AppDirs) : LinkDevice {
    override fun name(): String = "Nyx on " + System.getProperty("os.name").orEmpty()

    override fun platform(): String = BuildConfig.CLIENT_PLATFORM

    override fun cacheDirectory(): File = dirs.cache
}

/** A lock on the desktop ends the process, so a session is usable for as long as it is open. */
@Singleton
class OpenSessionCheck @Inject constructor(private val auth: AuthenticationStateManager) : SessionUsableCheck {
    override fun checkSessionUsable(): Boolean = auth.isSessionOpen()
}
