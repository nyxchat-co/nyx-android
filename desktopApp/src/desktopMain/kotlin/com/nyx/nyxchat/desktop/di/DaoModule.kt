package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.CallDao
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.diag.DiagEventDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.dao.GroupCallDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteAnswerOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingFrameDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingRemovalDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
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
import dagger.Module
import dagger.Provides

/** One provider for each DAO the database hands out, as the phone's database module has. */
@Module
object DaoModule {
    @Provides fun messageDao(database: AppDatabase): MessageDao = database.messageDao()

    @Provides fun conversationDao(database: AppDatabase): ConversationDao = database.conversationDao()

    @Provides fun contactDao(database: AppDatabase): ContactDao = database.contactDao()

    @Provides fun inboxJournalDao(database: AppDatabase): InboxJournalDao = database.inboxJournalDao()

    @Provides fun pendingInvitationDao(database: AppDatabase): PendingInvitationDao = database.pendingInvitationDao()

    @Provides fun groupInviteDao(database: AppDatabase): GroupInviteDao = database.groupInviteDao()

    @Provides fun groupMemberDao(database: AppDatabase): GroupMemberDao = database.groupMemberDao()

    @Provides fun groupRosterOutboxDao(database: AppDatabase): GroupRosterOutboxDao = database.groupRosterOutboxDao()

    @Provides fun groupLeaveOutboxDao(database: AppDatabase): GroupLeaveOutboxDao = database.groupLeaveOutboxDao()

    @Provides fun chatDeleteOutboxDao(database: AppDatabase): ChatDeleteOutboxDao = database.chatDeleteOutboxDao()

    @Provides fun groupRemoveOutboxDao(database: AppDatabase): GroupRemoveOutboxDao = database.groupRemoveOutboxDao()

    @Provides fun groupInviteAnswerOutboxDao(database: AppDatabase): GroupInviteAnswerOutboxDao = database.groupInviteAnswerOutboxDao()

    @Provides fun groupPendingRemovalDao(database: AppDatabase): GroupPendingRemovalDao = database.groupPendingRemovalDao()

    @Provides fun groupPendingFrameDao(database: AppDatabase): GroupPendingFrameDao = database.groupPendingFrameDao()

    @Provides fun endedGroupMembershipDao(database: AppDatabase): EndedGroupMembershipDao = database.endedGroupMembershipDao()

    @Provides fun attachmentDao(database: AppDatabase): AttachmentDao = database.attachmentDao()

    @Provides fun whistleFeaturesDao(database: AppDatabase): WhistleFeaturesDao = database.whistleFeaturesDao()

    @Provides fun mailboxDao(database: AppDatabase): MailboxDao = database.mailboxDao()

    @Provides fun ratchetDao(database: AppDatabase): RatchetDao = database.ratchetDao()

    @Provides fun deviceDao(database: AppDatabase): DeviceDao = database.deviceDao()

    @Provides fun diagEventDao(database: AppDatabase): DiagEventDao = database.diagEventDao()

    @Provides fun messageControlOutboxDao(database: AppDatabase): MessageControlOutboxDao = database.messageControlOutboxDao()

    @Provides fun hiddenCodeDao(database: AppDatabase): HiddenCodeDao = database.hiddenCodeDao()

    @Provides fun payDao(database: AppDatabase): PayDao = database.payDao()

    @Provides fun avatarDao(database: AppDatabase): AvatarDao = database.avatarDao()

    @Provides fun contactPictureDao(database: AppDatabase): ContactPictureDao = database.contactPictureDao()

    @Provides fun callDao(database: AppDatabase): CallDao = database.callDao()

    @Provides fun groupCallDao(database: AppDatabase): GroupCallDao = database.groupCallDao()

    @Provides fun groupRingKeyDao(database: AppDatabase): GroupRingKeyDao = database.groupRingKeyDao()
}
