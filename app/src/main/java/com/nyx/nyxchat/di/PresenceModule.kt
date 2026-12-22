package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.security.AndroidPresenceAlarm
import com.nyx.nyxchat.data.security.PreferencesPresenceStore
import com.nyx.nyxchat.data.security.SystemPresenceClock
import com.nyx.nyxchat.domain.security.PresenceAlarm
import com.nyx.nyxchat.domain.security.PresenceClock
import com.nyx.nyxchat.domain.security.PresenceReminder
import com.nyx.nyxchat.domain.security.PresenceStateStore
import com.nyx.nyxchat.domain.security.SessionLock
import com.nyx.nyxchat.domain.security.VaultDestroyer
import com.nyx.nyxchat.ui.notification.PresenceReminderNotifier
import com.nyx.nyxchat.ui.security.AppLockObserver
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Bindings of the presence check's ports. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PresenceModule {
    @Binds
    abstract fun bindStore(impl: PreferencesPresenceStore): PresenceStateStore

    @Binds
    abstract fun bindClock(impl: SystemPresenceClock): PresenceClock

    @Binds
    abstract fun bindAlarm(impl: AndroidPresenceAlarm): PresenceAlarm

    @Binds
    abstract fun bindReminder(impl: PresenceReminderNotifier): PresenceReminder

    @Binds
    abstract fun bindVaultDestroyer(impl: KeyVault): VaultDestroyer

    @Binds
    abstract fun bindSessionLock(impl: AppLockObserver): SessionLock
}
