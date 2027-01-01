package com.nyx.nyxchat.data.local.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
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
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.dao.PendingInvitationDao
import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.local.database.dao.WhistleFeaturesDao
import com.nyx.nyxchat.data.local.database.entity.AccountAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.AccountEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.entity.CallSeenEntity
import com.nyx.nyxchat.data.local.database.entity.ChatDeleteOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteAnswerOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupPendingFrameEntity
import com.nyx.nyxchat.data.local.database.entity.GroupPendingRemovalEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.HiddenCodeEntity
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.LinkPreviewThumbEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessagePendingOpEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity
import com.nyx.nyxchat.data.local.database.entity.PendingInvitationEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetAccountEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetPeerEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity
import com.nyx.nyxchat.data.local.database.entity.WhistleFeaturesEntity

/**
 * Test-only database configuration that bypasses all encryption.
 * This is identical to AppDatabase but without SQLCipher dependencies.
 */
@Database(
    entities = [
        MessageEntity::class,
        MessageRecipientEntity::class,
        MessageReactionEntity::class,
        MessagePendingOpEntity::class,
        MessageControlOutboxEntity::class,
        MessageTombstoneEntity::class,
        ConversationEntity::class,
        ConversationAvatarEntity::class,
        ContactPictureEntity::class,
        ContactEntity::class,
        GroupInviteEntity::class,
        IncomingGroupInviteEntity::class,
        GroupMemberEntity::class,
        GroupRosterOutboxEntity::class,
        GroupLeaveOutboxEntity::class,
        ChatDeleteOutboxEntity::class,
        GroupRemoveOutboxEntity::class,
        GroupInviteAnswerOutboxEntity::class,
        GroupPendingRemovalEntity::class,
        GroupPendingFrameEntity::class,
        EndedGroupMembershipEntity::class,
        InboxJournalEntity::class,
        PendingInvitationEntity::class,
        AttachmentEntity::class,
        AttachmentPreviewEntity::class,
        WhistleFeaturesEntity::class,
        LinkPreviewThumbEntity::class,
        RatchetAccountEntity::class,
        RatchetSessionEntity::class,
        RatchetPeerEntity::class,
        HiddenCodeEntity::class,
        AccountEntity::class,
        AccountAvatarEntity::class,
        CallEntity::class,
        CallSeenEntity::class,
        com.nyx.nyxchat.data.local.database.entity.GroupCallEntity::class,
        com.nyx.nyxchat.data.local.database.entity.GroupRingKeyEntity::class,
        com.nyx.nyxchat.data.local.database.entity.PayTokenEntity::class,
        com.nyx.nyxchat.data.local.database.entity.PayPendingIssueEntity::class,
        com.nyx.nyxchat.data.local.database.entity.PayFundedEntity::class,
        com.nyx.nyxchat.data.local.database.entity.PayParkedEntity::class,
        com.nyx.nyxchat.data.local.database.entity.PayCodeEntity::class,
        com.nyx.nyxchat.data.local.database.entity.MailboxEntity::class,
        com.nyx.nyxchat.data.local.database.entity.DeviceListEntity::class,
        com.nyx.nyxchat.data.local.database.entity.DeviceEntity::class,
        com.nyx.nyxchat.data.local.database.entity.SpareInEntity::class,
        com.nyx.nyxchat.data.local.database.entity.SpareOutEntity::class,
        com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity::class,
        com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity::class,
        com.nyx.nyxchat.data.local.database.entity.PendingUnlinkEntity::class,
        com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity::class,
        com.nyx.nyxchat.data.local.database.entity.SyncRevEntity::class,
        com.nyx.nyxchat.data.diag.DiagEventEntity::class,
    ],
    // The schema version of AppDatabase's archive check: a backup of this database is readable by the importer
    version = 22,
    exportSchema = false,
)
abstract class TestAppDatabase : RoomDatabase() {

    abstract fun messageDao(): MessageDao
    abstract fun conversationDao(): ConversationDao
    abstract fun contactDao(): ContactDao
    abstract fun groupInviteDao(): GroupInviteDao
    abstract fun groupMemberDao(): GroupMemberDao
    abstract fun groupRosterOutboxDao(): GroupRosterOutboxDao
    abstract fun groupLeaveOutboxDao(): GroupLeaveOutboxDao
    abstract fun chatDeleteOutboxDao(): ChatDeleteOutboxDao
    abstract fun groupRemoveOutboxDao(): GroupRemoveOutboxDao
    abstract fun groupInviteAnswerOutboxDao(): GroupInviteAnswerOutboxDao
    abstract fun groupPendingRemovalDao(): GroupPendingRemovalDao

    abstract fun groupPendingFrameDao(): GroupPendingFrameDao
    abstract fun endedGroupMembershipDao(): EndedGroupMembershipDao
    abstract fun inboxJournalDao(): InboxJournalDao
    abstract fun pendingInvitationDao(): PendingInvitationDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun whistleFeaturesDao(): WhistleFeaturesDao

    abstract fun ratchetDao(): RatchetDao
    abstract fun deviceDao(): com.nyx.nyxchat.data.local.database.dao.DeviceDao
    abstract fun messageControlOutboxDao(): MessageControlOutboxDao
    abstract fun hiddenCodeDao(): HiddenCodeDao
    abstract fun accountDao(): AccountDao

    abstract fun avatarDao(): AvatarDao
    abstract fun contactPictureDao(): ContactPictureDao
    abstract fun callDao(): com.nyx.nyxchat.data.local.database.dao.CallDao

    abstract fun groupCallDao(): com.nyx.nyxchat.data.local.database.dao.GroupCallDao

    abstract fun groupRingKeyDao(): com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao

    abstract fun payDao(): com.nyx.nyxchat.data.local.database.dao.PayDao

    abstract fun mailboxDao(): com.nyx.nyxchat.data.local.database.dao.MailboxDao
}
