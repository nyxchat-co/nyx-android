package com.nyx.nyxchat.data.local.di

import android.content.Context
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.crypto.DatabaseEncryptionHelper
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.CallDao
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.dao.GroupCallDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteAnswerOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingFrameDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingRemovalDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.HiddenCodeDao
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.dao.MailboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.dao.PayDao
import com.nyx.nyxchat.data.local.database.dao.PendingInvitationDao
import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.local.database.dao.WhistleFeaturesDao
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.local.database.transaction.RoomTransactionRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
class DatabaseModule {

    /**
     * Provides the encrypted AppDatabase instance using SQLCipher.
     *
     * The database is encrypted using a unique key derived from Android Keystore
     * via DatabaseEncryptionHelper, ensuring secure local storage.
     */
    @Provides
    @Singleton
    fun provideAppDatabase(
        @ApplicationContext appContext: Context,
        databaseEncryptionHelper: DatabaseEncryptionHelper,
    ): AppDatabase = databaseEncryptionHelper.createEncryptedDatabase(
        appContext,
        AppDatabase::class.java,
        AppConstants.Database.ROOM_FILE,
    )
        .build()
        .also { databaseEncryptionHelper.attachToLock(it) }

    /**
     * Provides MessageDao for message-related database operations.
     */
    @Provides
    fun provideMessageDao(appDatabase: AppDatabase): MessageDao = appDatabase.messageDao()

    /**
     * Provides ConversationDao for conversation-related database operations.
     */
    @Provides
    fun provideConversationDao(appDatabase: AppDatabase): ConversationDao = appDatabase.conversationDao()

    /**
     * Provides ContactDao for contact-related database operations.
     */
    @Provides
    fun provideContactDao(appDatabase: AppDatabase): ContactDao = appDatabase.contactDao()

    /**
     * Provides InboxJournalDao for the inbound journal.
     */
    @Provides
    fun provideInboxJournalDao(appDatabase: AppDatabase): InboxJournalDao = appDatabase.inboxJournalDao()

    /**
     * Provides PendingInvitationDao for the incoming connection invitations waiting for an answer.
     */
    @Provides
    fun providePendingInvitationDao(appDatabase: AppDatabase): PendingInvitationDao = appDatabase.pendingInvitationDao()

    /**
     * Provides GroupInviteDao for group invite operations.
     */
    @Provides
    fun provideGroupInviteDao(appDatabase: AppDatabase): GroupInviteDao = appDatabase.groupInviteDao()

    /**
     * Provides GroupMemberDao for group member operations.
     */
    @Provides
    fun provideGroupMemberDao(appDatabase: AppDatabase): GroupMemberDao = appDatabase.groupMemberDao()

    /**
     * Provides GroupRosterOutboxDao for the queue of rosters still owed to group members.
     */
    @Provides
    fun provideGroupRosterOutboxDao(appDatabase: AppDatabase): GroupRosterOutboxDao = appDatabase.groupRosterOutboxDao()

    /**
     * Provides GroupLeaveOutboxDao for the queue of leaves still owed to the members of groups we left.
     */
    @Provides
    fun provideGroupLeaveOutboxDao(appDatabase: AppDatabase): GroupLeaveOutboxDao = appDatabase.groupLeaveOutboxDao()

    /**
     * Provides ChatDeleteOutboxDao for the `chat-delete` requests owed to the peers of chats deleted for everyone.
     */
    @Provides
    fun provideChatDeleteOutboxDao(appDatabase: AppDatabase): ChatDeleteOutboxDao = appDatabase.chatDeleteOutboxDao()

    /**
     * Provides GroupRemoveOutboxDao for the queue of removals still owed to the members of groups we created.
     */
    @Provides
    fun provideGroupRemoveOutboxDao(appDatabase: AppDatabase): GroupRemoveOutboxDao = appDatabase.groupRemoveOutboxDao()

    /**
     * Provides GroupInviteAnswerOutboxDao for the queue of answers still owed to the inviters of groups we are already in.
     */
    @Provides
    fun provideGroupInviteAnswerOutboxDao(appDatabase: AppDatabase): GroupInviteAnswerOutboxDao = appDatabase.groupInviteAnswerOutboxDao()

    /**
     * Provides GroupPendingRemovalDao for the removals that wait until a group's creator is known.
     */
    @Provides
    fun provideGroupPendingRemovalDao(appDatabase: AppDatabase): GroupPendingRemovalDao = appDatabase.groupPendingRemovalDao()

    /**
     * Provides GroupPendingFrameDao for the frames that wait until the roster names their sender.
     */
    @Provides
    fun provideGroupPendingFrameDao(appDatabase: AppDatabase): GroupPendingFrameDao = appDatabase.groupPendingFrameDao()

    /**
     * Provides EndedGroupMembershipDao for the group DIDs of ours whose membership ended.
     */
    @Provides
    fun provideEndedGroupMembershipDao(appDatabase: AppDatabase): EndedGroupMembershipDao = appDatabase.endedGroupMembershipDao()

    /**
     * Provides AttachmentDao for attachment items and their previews.
     */
    @Provides
    fun provideAttachmentDao(appDatabase: AppDatabase): AttachmentDao = appDatabase.attachmentDao()

    /**
     * Provides WhistleFeaturesDao for what each whistle thread's organisation takes from the source.
     */
    @Provides
    fun provideWhistleFeaturesDao(appDatabase: AppDatabase): WhistleFeaturesDao = appDatabase.whistleFeaturesDao()

    /**
     * Provides MailboxDao for the mailboxes of the maximum anonymity mode.
     */
    @Provides
    fun provideMailboxDao(appDatabase: AppDatabase): MailboxDao = appDatabase.mailboxDao()

    /**
     * Provides the transaction runner repositories use to make multi-DAO writes atomic.
     */
    @Provides
    @Singleton
    fun provideDatabaseTransactionRunner(appDatabase: AppDatabase): DatabaseTransactionRunner = RoomTransactionRunner(appDatabase)

    /**
     * Provides RatchetDao for the pairwise Olm accounts, sessions and pinned peer identity keys.
     */
    @Provides
    fun provideRatchetDao(appDatabase: AppDatabase): RatchetDao = appDatabase.ratchetDao()

    /**
     * Provides DeviceDao for the device lists, devices, spare bundles, own devices and the sync outbox.
     */
    @Provides
    fun provideDeviceDao(appDatabase: AppDatabase): DeviceDao = appDatabase.deviceDao()

    /**
     * Provides MessageControlOutboxDao for the control frames still owed to a recipient.
     */
    @Provides
    fun provideMessageControlOutboxDao(appDatabase: AppDatabase): MessageControlOutboxDao = appDatabase.messageControlOutboxDao()

    /**
     * Provides HiddenCodeDao for the salted tag of the secret code that reveals the hidden chats.
     */
    @Provides
    fun provideHiddenCodeDao(appDatabase: AppDatabase): HiddenCodeDao = appDatabase.hiddenCodeDao()

    @Provides
    fun providePayDao(appDatabase: AppDatabase): PayDao = appDatabase.payDao()

    @Provides
    fun provideCallDao(appDatabase: AppDatabase): CallDao = appDatabase.callDao()

    @Provides
    fun provideGroupCallDao(appDatabase: AppDatabase): GroupCallDao = appDatabase.groupCallDao()

    @Provides
    fun provideGroupRingKeyDao(appDatabase: AppDatabase): GroupRingKeyDao = appDatabase.groupRingKeyDao()

    /**
     * Provides AccountDao for the display name, avatar and mediator DID.
     */
    @Provides
    fun provideAccountDao(appDatabase: AppDatabase): AccountDao = appDatabase.accountDao()

    @Provides
    fun provideAvatarDao(appDatabase: AppDatabase): AvatarDao = appDatabase.avatarDao()

    @Provides
    fun provideContactPictureDao(appDatabase: AppDatabase): ContactPictureDao = appDatabase.contactPictureDao()
}
