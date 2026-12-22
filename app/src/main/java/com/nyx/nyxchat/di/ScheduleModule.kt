package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.repository.MessageRepositoryImpl
import com.nyx.nyxchat.data.schedule.AndroidScheduledSendAlarm
import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import com.nyx.nyxchat.domain.message.schedule.ScheduledMessageRepository
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendAlarm
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Bindings of the scheduled send: the rows that wait for their time are the message
 * repository's, the alarm that wakes the app for them is the system's, and the time they are
 * judged by is the device's wall clock.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ScheduleModule {
    @Binds
    abstract fun bindScheduledMessageRepository(repository: MessageRepositoryImpl): ScheduledMessageRepository

    @Binds
    abstract fun bindScheduledSendAlarm(alarm: AndroidScheduledSendAlarm): ScheduledSendAlarm

    companion object {
        @Provides
        fun provideScheduleClock(): ScheduleClock = ScheduleClock { System.currentTimeMillis() }
    }
}
