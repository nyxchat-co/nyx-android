package com.nyx.nyxchat.desktop.call

import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.desktop.shell.WindowFocus
import com.nyx.nyxchat.domain.call.CallEnvironment
import javax.inject.Inject
import javax.inject.Singleton

/** The state the call machine reads at each decision. A lock ends the process, so keys that are open are usable, and a desktop has no keyguard. */
@Singleton
class DesktopCallEnvironment @Inject constructor(
    private val navia: NaviaManager,
    private val focus: WindowFocus,
    private val routeStore: MediatorRouteStore,
    private val engagement: CallEngagement,
) : CallEnvironment {
    override fun keysOpen(): Boolean = navia.isInitialized()

    override fun sessionUsable(): Boolean = navia.isInitialized()

    override fun keyguardLocked(): Boolean = false

    override fun inForeground(): Boolean = focus.active

    override fun usesTor(): Boolean = routeStore.isTor

    override fun otherCallEngaged(): Boolean = engagement.groupEngaged
}
