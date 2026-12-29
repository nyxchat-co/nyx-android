package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.notification.NotificationAccessRepositoryImpl
import com.nyx.nyxchat.data.notification.WakeHints
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.NotificationPermissionPrompter
import com.nyx.nyxchat.domain.notification.PushRingNotices
import com.nyx.nyxchat.domain.notification.WakeHintsKeeper
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.repository.NotificationAccessRepository
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import com.nyx.nyxchat.ui.notification.SystemIncomingNotifier
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Bindings of the app's notifications: the domain ports the UI layer implements, and the
 * platform state behind the notification permission. Nothing bound here opens a file or a key
 * when it is built, so `AuthenticationStateManager`, which the Application builds at process
 * start, the inbound handlers and the push wake handler can hold them.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class NotificationModule {
    @Binds
    abstract fun bindIncomingNotifier(impl: SystemIncomingNotifier): IncomingNotifier

    @Binds
    abstract fun bindWakeNotifier(impl: SystemIncomingNotifier): WakeNotifier

    @Binds
    abstract fun bindPushRingNotices(impl: SystemIncomingNotifier): PushRingNotices

    @Binds
    abstract fun bindIncomingNotificationsClearer(impl: SystemIncomingNotifier): IncomingNotificationsClearer

    @Binds
    abstract fun bindWakeHintsKeeper(impl: WakeHints): WakeHintsKeeper

    @Binds
    abstract fun bindNotificationPermissionPrompter(impl: NotificationPermissionRequester): NotificationPermissionPrompter

    @Binds
    @Singleton
    abstract fun bindNotificationAccessRepository(impl: NotificationAccessRepositoryImpl): NotificationAccessRepository
}
