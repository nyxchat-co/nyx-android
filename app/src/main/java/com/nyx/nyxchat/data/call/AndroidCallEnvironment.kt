package com.nyx.nyxchat.data.call

import android.app.KeyguardManager
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.platform.hasPermission
import com.nyx.nyxchat.ui.security.AppLockObserver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** What the call state machine needs from the OS and the app lock, read fresh at each decision (`docs/protocols/calls.md`, "State machine"). */
@Singleton
class AndroidCallEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
    private val navia: NaviaManager,
    private val appLock: dagger.Lazy<AppLockObserver>,
    private val routeStore: MediatorRouteStore,
    private val engagement: CallEngagement,
) : CallEnvironment {
    override fun keysOpen(): Boolean = navia.isInitialized()

    override fun sessionUsable(): Boolean = navia.isInitialized() && appLock.get().isSessionUsable

    override fun keyguardLocked(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true

    override fun inForeground(): Boolean = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    override fun usesTor(): Boolean = routeStore.isTor

    override fun microphoneGranted(): Boolean = hasPermission(context, AppPermission.Microphone)

    override fun otherCallEngaged(): Boolean = engagement.groupEngaged
}
