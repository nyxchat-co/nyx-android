package com.nyx.nyxchat.di

import android.os.SystemClock
import com.nyx.nyxchat.data.call.AndroidCallDeviceSignals
import com.nyx.nyxchat.data.call.AndroidCallEnvironment
import com.nyx.nyxchat.data.call.AndroidCallSurface
import com.nyx.nyxchat.data.call.AutoLaunchOffer
import com.nyx.nyxchat.data.call.CallDeviceSignals
import com.nyx.nyxchat.data.call.CallFrameHandler
import com.nyx.nyxchat.data.call.CallRuntime
import com.nyx.nyxchat.data.call.CallSurface
import com.nyx.nyxchat.data.call.CallSystem
import com.nyx.nyxchat.data.call.LockScreenCallsOffer
import com.nyx.nyxchat.data.call.TelecomCallAdapter
import com.nyx.nyxchat.data.call.WallClock
import com.nyx.nyxchat.data.websocket.CallFrameSink
import com.nyx.nyxchat.domain.call.AutoLaunchPrompt
import com.nyx.nyxchat.domain.call.CallClock
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.domain.call.CallEventSink
import com.nyx.nyxchat.domain.call.GenericRingPort
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** The call layer's bindings (`docs/protocols/calls.md`, "On the device"). Every one is lazy at its use: nothing builds a call before a call needs it. */
@Module
@InstallIn(SingletonComponent::class)
abstract class CallModule {
    @Binds
    abstract fun bindCallEventSink(runtime: CallRuntime): CallEventSink

    @Binds
    abstract fun bindGenericRing(runtime: CallRuntime): GenericRingPort

    @Binds
    abstract fun bindCallController(runtime: CallRuntime): CallController

    @Binds
    abstract fun bindCallFrameSink(handler: CallFrameHandler): CallFrameSink

    @Binds
    abstract fun bindRingDismisser(client: com.nyx.nyxchat.data.call.RingDismissClient): com.nyx.nyxchat.domain.call.RingDismisser

    @Binds
    abstract fun bindCallLog(impl: com.nyx.nyxchat.data.call.CallLogRepositoryImpl): com.nyx.nyxchat.domain.call.CallLogRepository

    @Binds
    abstract fun bindCallVideo(video: com.nyx.nyxchat.data.call.webrtc.WebRtcVideo): com.nyx.nyxchat.domain.call.CallVideo

    @Binds
    abstract fun bindCallSurface(surface: AndroidCallSurface): CallSurface

    @Binds
    abstract fun bindCallEnvironment(environment: AndroidCallEnvironment): CallEnvironment

    @Binds
    abstract fun bindCallSystem(adapter: TelecomCallAdapter): CallSystem

    @Binds
    abstract fun bindCallDeviceSignals(signals: AndroidCallDeviceSignals): CallDeviceSignals

    @Binds
    abstract fun bindLockScreenCallsPrompt(offer: LockScreenCallsOffer): LockScreenCallsPrompt

    @Binds
    abstract fun bindAutoLaunchPrompt(offer: AutoLaunchOffer): AutoLaunchPrompt

    companion object {
        @Provides
        fun provideCallClock(): CallClock = CallClock { SystemClock.elapsedRealtime() }

        @Provides
        fun provideWallClock(): WallClock = WallClock { System.currentTimeMillis() }
    }
}
