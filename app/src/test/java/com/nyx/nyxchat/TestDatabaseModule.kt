package com.nyx.nyxchat

import android.content.Context
import androidx.room.Room
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.CallDao
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.HiddenCodeDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Test module that replaces DatabaseModule for unit tests.
 * Provides unencrypted in-memory database to avoid SQLCipher KeyStore issues.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [com.nyx.nyxchat.data.local.di.DatabaseModule::class],
)
object TestDatabaseModule {

    @Provides
    @Singleton
    fun provideAppDatabase(
        @ApplicationContext context: Context,
    ): AppDatabase {
        // Create unencrypted in-memory database for tests to avoid SQLCipher KeyStore issues
        return Room.inMemoryDatabaseBuilder(
            context,
            AppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()
    }

    @Provides
    fun provideMessageDao(appDatabase: AppDatabase): MessageDao = appDatabase.messageDao()

    @Provides
    fun provideConversationDao(appDatabase: AppDatabase): ConversationDao = appDatabase.conversationDao()

    @Provides
    fun provideContactDao(appDatabase: AppDatabase): ContactDao = appDatabase.contactDao()

    @Provides
    fun provideHiddenCodeDao(appDatabase: AppDatabase): HiddenCodeDao = appDatabase.hiddenCodeDao()

    @Provides
    fun provideAccountDao(appDatabase: AppDatabase): AccountDao = appDatabase.accountDao()

    @Provides
    fun provideAvatarDao(appDatabase: AppDatabase): AvatarDao = appDatabase.avatarDao()

    @Provides
    fun provideContactPictureDao(appDatabase: AppDatabase): ContactPictureDao = appDatabase.contactPictureDao()

    @Provides
    fun providePayDao(appDatabase: AppDatabase): com.nyx.nyxchat.data.local.database.dao.PayDao = appDatabase.payDao()

    @Provides
    fun provideMailboxDao(appDatabase: AppDatabase): com.nyx.nyxchat.data.local.database.dao.MailboxDao = appDatabase.mailboxDao()

    @Provides
    fun provideCallDao(appDatabase: AppDatabase): CallDao = appDatabase.callDao()

    @Provides
    fun provideGroupCallDao(appDatabase: AppDatabase): com.nyx.nyxchat.data.local.database.dao.GroupCallDao = appDatabase.groupCallDao()

    @Provides
    fun provideGroupRingKeyDao(appDatabase: AppDatabase): com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao = appDatabase.groupRingKeyDao()
}
