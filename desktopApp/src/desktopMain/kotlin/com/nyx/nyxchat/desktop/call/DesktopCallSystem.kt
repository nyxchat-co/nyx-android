package com.nyx.nyxchat.desktop.call

import com.nyx.nyxchat.data.call.CallAudio
import com.nyx.nyxchat.data.call.CallDeviceSignals
import com.nyx.nyxchat.data.call.CallSystem
import com.nyx.nyxchat.data.call.GroupCallHooks
import com.nyx.nyxchat.desktop.network.DesktopNetwork
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** A computer has no call layer of its own: audio goes where the person picked on the call window, and no system call is registered. */
@Singleton
class DesktopCallSystem @Inject constructor() : CallSystem {
    override val audio: Flow<CallAudio> = flowOf(CallAudio())

    override val systemMuted: Flow<Boolean> = flowOf(false)

    override fun requestRoute(route: CallRoute) = Unit

    override fun followGroup(callId: String?, video: Boolean, hooks: GroupCallHooks) = Unit

    override fun endGroup() = Unit
}

/** A change of the default network restarts the call's ICE; a desktop has no keyguard to report. */
@Singleton
class DesktopCallDeviceSignals @Inject constructor(private val network: DesktopNetwork) : CallDeviceSignals {
    override fun start(scope: CoroutineScope, send: suspend (CallEvent) -> Unit) {
        scope.launch { network.changes.collect { send(CallEvent.NetworkChanged) } }
    }
}
