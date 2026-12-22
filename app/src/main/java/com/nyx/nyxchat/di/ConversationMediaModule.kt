package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.repository.ConversationMediaRepositoryImpl
import com.nyx.nyxchat.domain.attachment.repository.ConversationMediaRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** The binding of the lists on a conversation's media screen ("Media, links and files"). */
@Module
@InstallIn(SingletonComponent::class)
abstract class ConversationMediaModule {
    @Binds
    abstract fun bindConversationMediaRepository(repository: ConversationMediaRepositoryImpl): ConversationMediaRepository
}
