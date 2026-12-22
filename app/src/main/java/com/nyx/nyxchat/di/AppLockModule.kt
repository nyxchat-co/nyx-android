package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.security.AndroidAppLockAlarm
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.auth.SessionOpenWaiting
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.ui.security.AppLockObserver
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

/**
 * Bindings of the app lock's ports (`docs/protocols/push.md`, "What a woken app does").
 *
 * [EngagedCallHook] is [NoEngagedCallHook] while the app has no calls. [LockDeadlineCheck] and
 * [SessionUsableCheck] are [AppLockObserver], which owns the deadline. [SessionOpenWaiting] is
 * [AuthenticationStateManager], which knows when Navia is open. [AppLockAlarm] is the system alarm
 * that wakes a frozen process at the deadline. The [AppLockCleanup] set is
 * declared here so that it exists while it is empty; features add theirs with `@IntoSet`
 * (attachments' `TransferModule`).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppLockModule {
    @Binds
    abstract fun bindEngagedCallHook(hook: CallEngagement): EngagedCallHook

    @Binds
    abstract fun bindLockDeadlineCheck(observer: AppLockObserver): LockDeadlineCheck

    @Binds
    abstract fun bindSessionUsableCheck(observer: AppLockObserver): SessionUsableCheck

    @Binds
    abstract fun bindAppLockAlarm(alarm: AndroidAppLockAlarm): AppLockAlarm

    @Binds
    abstract fun bindSessionOpenWaiting(manager: AuthenticationStateManager): SessionOpenWaiting

    @Multibinds
    abstract fun appLockCleanups(): Set<AppLockCleanup>
}
