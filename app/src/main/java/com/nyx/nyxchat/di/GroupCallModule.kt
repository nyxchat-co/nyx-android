package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.call.GroupCallRingNotifier
import com.nyx.nyxchat.data.gcall.AndroidInterruptions
import com.nyx.nyxchat.data.gcall.GroupCallAnnouncerImpl
import com.nyx.nyxchat.data.gcall.GroupCallGate
import com.nyx.nyxchat.data.gcall.GroupCallRepositoryImpl
import com.nyx.nyxchat.data.gcall.GroupCallRuntime
import com.nyx.nyxchat.data.gcall.Interruptions
import com.nyx.nyxchat.data.gcall.LiveKitGroupCallMedia
import com.nyx.nyxchat.data.gcall.RatchetPairCipher
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallMediaPort
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/** The group-call layer's bindings (`docs/protocols/group-calls.md`). */
@Module
@InstallIn(SingletonComponent::class)
abstract class GroupCallModule {
    @Binds
    abstract fun bindGroupCallRepository(impl: GroupCallRepositoryImpl): GroupCallRepository

    @Binds
    abstract fun bindGroupCallGate(gate: GroupCallGate): GroupCallGatePort

    @Binds
    abstract fun bindGroupCallController(runtime: GroupCallRuntime): GroupCallController

    @Binds
    abstract fun bindGroupCallMedia(media: LiveKitGroupCallMedia): GroupCallMediaPort

    @Binds
    abstract fun bindGroupCallVideo(media: LiveKitGroupCallMedia): GroupCallVideo

    @Binds
    abstract fun bindGroupCallPairCipher(cipher: RatchetPairCipher): GroupCallPairCipher

    @Binds
    abstract fun bindGroupCallAnnouncer(impl: GroupCallAnnouncerImpl): GroupCallAnnouncer

    @Binds
    abstract fun bindInterruptions(impl: AndroidInterruptions): Interruptions

    @Binds
    abstract fun bindGroupCallRinger(impl: GroupCallRingNotifier): GroupCallRinger

    /** The lock takes down a group call's ring, whose Join would need the session. */
    @Binds
    @IntoSet
    abstract fun bindGroupCallRingLockCleanup(impl: GroupCallRingNotifier): AppLockCleanup

    /** The lock stops the watch of a ringing call's room with the ring. */
    @Binds
    @IntoSet
    abstract fun bindGroupCallRingWatchLockCleanup(impl: GroupCallAnnouncerImpl): AppLockCleanup
}
