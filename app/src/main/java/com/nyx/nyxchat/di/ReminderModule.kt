package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.reminder.AndroidReminderAlarm
import com.nyx.nyxchat.data.reminder.ReminderIndexStore
import com.nyx.nyxchat.data.reminder.ReminderRepositoryImpl
import com.nyx.nyxchat.domain.reminder.ReminderAlarm
import com.nyx.nyxchat.domain.reminder.ReminderIndex
import com.nyx.nyxchat.domain.reminder.ReminderNotifier
import com.nyx.nyxchat.domain.reminder.ReminderRepository
import com.nyx.nyxchat.domain.reminder.ReminderWipe
import com.nyx.nyxchat.domain.reminder.Reminders
import com.nyx.nyxchat.ui.notification.SystemReminderNotifier
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Bindings of the note reminders: the rows are the database's, the index and the alarm are the device's. */
@Module
@InstallIn(SingletonComponent::class)
abstract class ReminderModule {
    @Binds
    abstract fun bindReminderRepository(repository: ReminderRepositoryImpl): ReminderRepository

    @Binds
    abstract fun bindReminderIndex(store: ReminderIndexStore): ReminderIndex

    @Binds
    abstract fun bindReminderAlarm(alarm: AndroidReminderAlarm): ReminderAlarm

    @Binds
    abstract fun bindReminderWipe(reminders: Reminders): ReminderWipe

    @Binds
    abstract fun bindReminderNotifier(notifier: SystemReminderNotifier): ReminderNotifier
}
