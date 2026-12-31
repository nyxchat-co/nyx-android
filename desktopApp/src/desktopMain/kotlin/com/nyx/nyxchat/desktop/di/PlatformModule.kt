package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.data.repository.OnboardingRepositoryImpl
import com.nyx.nyxchat.data.repository.UserRepositoryImpl
import com.nyx.nyxchat.data.security.MonotonicClock
import com.nyx.nyxchat.desktop.ports.DesktopLanguageRepository
import com.nyx.nyxchat.desktop.ports.DesktopErasedNotice
import com.nyx.nyxchat.desktop.ports.NoOldInstall
import com.nyx.nyxchat.desktop.ports.NoWipeMarker
import com.nyx.nyxchat.desktop.ports.PresenceOff
import com.nyx.nyxchat.desktop.ports.SystemPresenceClock
import com.nyx.nyxchat.desktop.security.DesktopMonotonicClock
import com.nyx.nyxchat.desktop.shell.AppForeground
import com.nyx.nyxchat.desktop.shell.BackgroundWork
import com.nyx.nyxchat.desktop.shell.DesktopIncomingNotifier
import com.nyx.nyxchat.desktop.shell.DesktopRelauncher
import com.nyx.nyxchat.desktop.shell.DesktopTray
import com.nyx.nyxchat.desktop.shell.InProcessBackgroundWork
import com.nyx.nyxchat.desktop.shell.NotificationSink
import com.nyx.nyxchat.desktop.shell.systemNotificationSink
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.repository.LanguageRepository
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.security.PresenceAlarm
import com.nyx.nyxchat.domain.security.PresenceClock
import com.nyx.nyxchat.domain.security.PresenceReminder
import com.nyx.nyxchat.domain.security.PresenceStateStore
import com.nyx.nyxchat.domain.security.SessionLock
import com.nyx.nyxchat.domain.transfer.AppRestarter
import com.nyx.nyxchat.domain.transfer.ErasedNoticeStore
import com.nyx.nyxchat.domain.transfer.OldInstallProbe
import com.nyx.nyxchat.domain.transfer.WipeMarker
import com.nyx.nyxchat.resources.ResourceLocaleSource
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.error.ErrorHandlerImpl
import dagger.Binds
import dagger.Module
import dagger.Provides
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
interface PlatformModule {
    @Binds fun errorHandler(impl: ErrorHandlerImpl): ErrorHandler

    @Binds fun userRepository(impl: UserRepositoryImpl): UserRepository

    @Binds fun onboardingRepository(impl: OnboardingRepositoryImpl): OnboardingRepository

    @Binds fun languageRepository(impl: DesktopLanguageRepository): LanguageRepository

    @Binds fun resourceLocale(impl: DesktopLanguageRepository): ResourceLocaleSource

    @Binds fun oldInstallProbe(impl: NoOldInstall): OldInstallProbe

    @Binds fun wipeMarker(impl: NoWipeMarker): WipeMarker

    @Binds fun erasedNoticeStore(impl: DesktopErasedNotice): ErasedNoticeStore

    @Binds fun appRestarter(impl: DesktopRelauncher): AppRestarter

    @Binds fun presenceStateStore(impl: PresenceOff): PresenceStateStore

    @Binds fun presenceAlarm(impl: PresenceOff): PresenceAlarm

    @Binds fun presenceReminder(impl: PresenceOff): PresenceReminder

    @Binds fun sessionLock(impl: DesktopRelauncher): SessionLock

    @Binds fun incomingNotifier(impl: DesktopIncomingNotifier): IncomingNotifier

    @Binds fun incomingNotificationsClearer(impl: DesktopIncomingNotifier): IncomingNotificationsClearer

    @Binds fun wakeNotifier(impl: DesktopIncomingNotifier): WakeNotifier

    @Binds fun appVisibility(impl: AppForeground): AppVisibility

    @Binds fun backgroundWork(impl: InProcessBackgroundWork): BackgroundWork

    @Binds fun monotonicClock(impl: DesktopMonotonicClock): MonotonicClock

    @Binds fun presenceClock(impl: SystemPresenceClock): PresenceClock

    companion object {
        @Provides
        @Singleton
        fun notificationSink(tray: DesktopTray): NotificationSink = systemNotificationSink(System.getProperty("os.name"), tray)

        @Provides
        @Singleton
        @ApplicationScope
        fun applicationScope(): CoroutineScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Logger.e("ApplicationScope", "A background job failed: ${e.javaClass.simpleName}") },
        )
    }
}
