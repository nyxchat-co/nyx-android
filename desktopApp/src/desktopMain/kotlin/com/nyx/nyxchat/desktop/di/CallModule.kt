package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.call.CallDeviceSignals
import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.call.CallFrameHandler
import com.nyx.nyxchat.data.call.CallRuntime
import com.nyx.nyxchat.data.call.CallSurface
import com.nyx.nyxchat.data.call.CallSystem
import com.nyx.nyxchat.data.call.DirectoryCallDevices
import com.nyx.nyxchat.data.call.PeerLinkFactory
import com.nyx.nyxchat.data.call.rust.NaviaDeviceSelector
import com.nyx.nyxchat.data.call.rust.RustCallVideo
import com.nyx.nyxchat.data.call.rust.RustGroupCallMedia
import com.nyx.nyxchat.data.call.rust.RustPeerLinkFactory
import com.nyx.nyxchat.data.gcall.GroupCallAnnouncerImpl
import com.nyx.nyxchat.data.gcall.GroupCallGate
import com.nyx.nyxchat.data.gcall.GroupCallRuntime
import com.nyx.nyxchat.data.gcall.Interruptions
import com.nyx.nyxchat.data.gcall.DeviceGroupCallSeats
import com.nyx.nyxchat.data.gcall.RatchetPairCipher
import com.nyx.nyxchat.data.websocket.CallFrameSink
import com.nyx.nyxchat.desktop.call.DesktopCallDeviceSignals
import com.nyx.nyxchat.desktop.call.DesktopCallEnvironment
import com.nyx.nyxchat.desktop.call.DesktopCallSurface
import com.nyx.nyxchat.desktop.call.DesktopCallSystem
import com.nyx.nyxchat.desktop.call.DesktopGroupCallRinger
import com.nyx.nyxchat.desktop.shell.FocusState
import com.nyx.nyxchat.desktop.shell.SystemFocus
import com.nyx.nyxchat.desktop.shell.systemFocus
import com.nyx.nyxchat.di.CallMediaDispatcher
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.call.CallClock
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.domain.call.CallEventSink
import com.nyx.nyxchat.domain.call.GenericRingPort
import com.nyx.nyxchat.domain.call.RingDismisser
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallMediaPort
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.utils.elapsedRealtimeMs
import dagger.Binds
import dagger.Module
import dagger.Provides
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Singleton

/** The calls: the navia call library behind the link, room and video seams the engines are written against, and the runtimes that carry the state machines on the desktop. */
@Module
abstract class CallModule {
    @Binds abstract fun peerLinks(impl: RustPeerLinkFactory): PeerLinkFactory

    @Binds abstract fun callVideo(impl: RustCallVideo): CallVideo

    @Binds abstract fun groupCallMedia(impl: RustGroupCallMedia): GroupCallMediaPort

    @Binds abstract fun groupCallVideo(impl: RustGroupCallMedia): GroupCallVideo

    @Binds abstract fun devices(impl: NaviaDeviceSelector): CallDeviceSelector

    @Binds abstract fun callController(impl: CallRuntime): CallController

    @Binds abstract fun callEvents(impl: CallRuntime): CallEventSink

    @Binds abstract fun genericRing(impl: CallRuntime): GenericRingPort

    @Binds abstract fun groupCallController(impl: GroupCallRuntime): GroupCallController

    @Binds abstract fun callFrames(impl: CallFrameHandler): CallFrameSink

    @Binds abstract fun callEnvironment(impl: DesktopCallEnvironment): CallEnvironment

    @Binds abstract fun callSurface(impl: DesktopCallSurface): CallSurface

    @Binds abstract fun callSystem(impl: DesktopCallSystem): CallSystem

    @Binds abstract fun callDeviceSignals(impl: DesktopCallDeviceSignals): CallDeviceSignals

    @Binds abstract fun callDevices(impl: DirectoryCallDevices): CallDevices

    @Binds abstract fun engagedCallHook(impl: CallEngagement): EngagedCallHook

    @Binds abstract fun groupCallGate(impl: GroupCallGate): GroupCallGatePort

    @Binds abstract fun groupCallPairCipher(impl: RatchetPairCipher): GroupCallPairCipher

    @Binds abstract fun groupCallSeats(impl: DeviceGroupCallSeats): GroupCallSeats

    @Binds abstract fun groupCallAnnouncer(impl: GroupCallAnnouncerImpl): GroupCallAnnouncer

    @Binds abstract fun groupCallRinger(impl: DesktopGroupCallRinger): GroupCallRinger

    companion object {
        // A desktop is woken by no ring, so it has no ring to dismiss
        @Provides
        fun ringDismisser(): RingDismisser = RingDismisser.None

        @Provides
        fun callClock(): CallClock = CallClock { elapsedRealtimeMs() }

        @Provides
        @Singleton
        fun focus(): SystemFocus = systemFocus(System.getProperty("os.name"))

        @Provides
        @Singleton
        fun interruptions(focus: SystemFocus): Interruptions = Interruptions { focus.state() != FocusState.ON }

        @Provides
        @Singleton
        @CallMediaDispatcher
        fun callMediaDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    }
}
