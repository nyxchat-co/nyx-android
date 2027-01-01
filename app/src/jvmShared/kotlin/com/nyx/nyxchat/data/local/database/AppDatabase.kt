package com.nyx.nyxchat.data.local.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.nyx.nyxchat.data.diag.DiagEventDao
import com.nyx.nyxchat.data.diag.DiagEventEntity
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
import com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import com.nyx.nyxchat.data.local.database.entity.GroupCallEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteAnswerOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupPendingFrameEntity
import com.nyx.nyxchat.data.local.database.entity.GroupPendingRemovalEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRingKeyEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.HiddenCodeEntity
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.LinkPreviewThumbEntity
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessagePendingOpEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.PayCodeEntity
import com.nyx.nyxchat.data.local.database.entity.PayFundedEntity
import com.nyx.nyxchat.data.local.database.entity.PayParkedEntity
import com.nyx.nyxchat.data.local.database.entity.PayPendingIssueEntity
import com.nyx.nyxchat.data.local.database.entity.PayTokenEntity
import com.nyx.nyxchat.data.local.database.entity.PendingInvitationEntity
import com.nyx.nyxchat.data.local.database.entity.PendingUnlinkEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetAccountEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetPeerEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import com.nyx.nyxchat.data.local.database.entity.SpareOutEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.entity.WhistleFeaturesEntity

/**
 * Room database configuration for the application.
 *
 * This database is encrypted using SQLCipher for secure local storage.
 * The encryption is handled by [DatabaseEncryptionHelper] which generates
 * a unique encryption key derived from the master key stored in Android Keystore.
 *
 * Current schema version: 35
 *
 * Entities:
 * - [MessageEntity]: Stores decrypted messages for fast local access
 * - [MessageRecipientEntity]: Where each recipient's copy of one of our group messages stands
 * - [MessageReactionEntity]: One reactor's reaction to one message
 * - [MessagePendingOpEntity]: Reactions and edits that arrived before their message, applied when it is stored; never exported
 * - [MessageControlOutboxEntity]: The control frames about a message still owed to a recipient, replayed on reconnect
 * - [MessageTombstoneEntity]: Messages deleted or expired here, whose resend is never stored
 * - [ConversationEntity]: Stores conversation metadata and participants
 * - [ConversationAvatarEntity]: The picture a contact or a group's creator set, apart from the conversation row
 * - [ContactEntity]: Stores contact information with DIDs for DIDComm messaging
 * - [InboxJournalEntity]: The inbound journal: every frame taken in, until its handlers have run and it is ACKed
 * - [PendingInvitationEntity]: Incoming connection invitations waiting for the user's answer
 * - [GroupInviteEntity]: Tracks outgoing group invites we've sent, and the group DID each was accepted from
 * - [IncomingGroupInviteEntity]: Tracks incoming group invites we've received
 * - [GroupMemberEntity]: Tracks members of each group with their group DIDs
 * - [GroupRosterOutboxEntity]: Members still waiting for their group's roster, replayed on reconnect
 * - [ChatDeleteOutboxEntity]: `chat-delete` requests still owed to the peers of direct chats deleted for everyone, which outlive the chat
 * - [GroupLeaveOutboxEntity]: Members of a group we left still waiting for our leave, replayed on reconnect
 * - [GroupRemoveOutboxEntity]: Members still waiting for a removal we sent as the group's creator, replayed on reconnect
 * - [GroupInviteAnswerOutboxEntity]: Invites to a group we are already in whose inviter still waits for our answer, replayed on reconnect
 * - [GroupPendingFrameEntity]: Chat and attachment frames from a sender the roster does not name yet, replayed once it does
 * - [GroupPendingRemovalEntity]: Removals that arrived before we knew the group's creator, applied once a roster names it
 * - [EndedGroupMembershipEntity]: The group DIDs of ours whose membership ended, why, and whether their keys are gone
 * - [RatchetAccountEntity], [RatchetSessionEntity], [RatchetPeerEntity]: The pairwise Olm accounts, sessions and pinned peer identity keys; never exported
 * - [AttachmentEntity]: One item of an attachment message, with its blob key and transfer state
 * - [AttachmentPreviewEntity]: The thumbnail or waveform of an attachment item
 * - [WhistleFeaturesEntity]: What each whistle thread's organisation takes from the source
 * - [HiddenCodeEntity]: The salted tag of the secret code that reveals the hidden chats; never exported
 * - [AccountAvatarEntity]: Our own profile picture
 * - [CallEntity]: One row of the visible call log
 * - [CallSeenEntity]: The hashes of the calls the device has rung, filed or ended, so a replayed offer never rings twice
 * - [PayTokenEntity], [PayPendingIssueEntity], [PayFundedEntity], [PayParkedEntity], [PayCodeEntity]: The subscription wallet (`docs/protocols/pay.md`); only fresh tokens and the codes are exported
 * - [AccountEntity]: The display name, avatar and mediator DID, which the lock screen does not read; carried by a backup's settings record, never as rows
 *
 * All data is encrypted at rest using SQLCipher with Android Keystore-derived keys.
 *
 * Version 18 is the squash that replaced `processed_messages` with the inbound journal and added the
 * pending-invitation table, and version 19 squashes in the message key: `messages.id` is a key of this
 * device only and `(wire_sender_id, wire_id)` is unique, since a message id is unique per sender and not
 * across senders. Version 20 adds the three ratchet tables (`ratchet_accounts`, `ratchet_sessions`,
 * `ratchet_peers`). Version 21 squashes in the control frames (`chat-timer`, `reaction`,
 * `message-edit`, `contact-confirm`) and the `timer` and `view_once` body fields: the lifetime,
 * view-once, edit and delete columns of `messages`, the disappearing-messages and verification
 * columns of `conversations`, the timer of an incoming group invite, and the tables
 * `message_reactions`, `message_pending_ops`, `message_control_outbox` and `message_tombstones`.
 * Version 22 squashes in the chat-list actions: the `is_hidden` and `marked_unread` columns of `conversations` and the
 * `hidden_code` table, and the `conversation_id` and `message_timestamp` that `attachments` keeps of its
 * message, which a conversation's media screen reads its items by. Version 23 squashes in the scheduled send: the `scheduled_at` column of `messages`
 * and its `(status, scheduled_at)` index. Version 24 squashes in the `account` table. Version 25 squashes in the `chat_delete_outbox` table and the `erase` column of `group_leave_outbox`. Version 28 squashes in the four `pay_*` wallet tables. Version 29 squashes in the `pair_secret` column of `conversations`. Versions 30 and 31 squash in the `wake_pad_seed` column of `account` and the six multi-device tables (`device_lists`, `devices`, `spares_in`, `spares_out`, `own_devices`, `sync_outbox`). Version 32 squashes in the `diag_event` table of the diagnostic log. Version 33 squashes in the `pending_unlinks` table of removed devices that were not yet told to leave. Version 34 squashes in the `moves_to` column of `mailboxes`. Version 35 squashes in the `group_ring_keys` table. `wire_sender_id` is the DID the message travelled under and moves only with a whistle organisation's
 * thread (`docs/protocols/whistles.md`, "Handshake messages"); `sender_id` is the DID it is attributed to here, which also moves when we join a group again. A database file from before the vault is never opened, since with no key vault
 * the device is wiped as a fresh install.
 *
 * Version 35 is the first public release's, and nothing migrates from an earlier one. A later version needs a migration for
 * every step from 35 in [MIGRATIONS]: without it Room refuses the file, and nobody gets past the unlock.
 * `scripts/ci-hygiene.sh schema` fails until there is one. An entity changed without a new version is refused the same way, so
 * 35's export never changes: the script pins its hash, and a pull request fails when its build writes another export.
 *
 * The schema is exported to `app/schemas` (KSP `room.schemaLocation`) and committed. A backup names this version, and nyx-ios
 * refuses one newer than its `AppDatabaseSchema.androidVersion`, so raise that number in the same change.
 */
@Database(
    entities = [
        MessageEntity::class,
        MessageRecipientEntity::class,
        MessageReactionEntity::class,
        MessagePendingOpEntity::class,
        MessageControlOutboxEntity::class,
        MessageTombstoneEntity::class,
        LinkPreviewThumbEntity::class,
        ConversationEntity::class,
        ConversationAvatarEntity::class,
        ContactEntity::class,
        ContactPictureEntity::class,
        InboxJournalEntity::class,
        PendingInvitationEntity::class,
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
        AttachmentEntity::class,
        AttachmentPreviewEntity::class,
        WhistleFeaturesEntity::class,
        MailboxEntity::class,
        RatchetAccountEntity::class,
        RatchetSessionEntity::class,
        RatchetPeerEntity::class,
        HiddenCodeEntity::class,
        AccountEntity::class,
        AccountAvatarEntity::class,
        CallEntity::class,
        CallSeenEntity::class,
        GroupCallEntity::class,
        GroupRingKeyEntity::class,
        PayTokenEntity::class,
        PayPendingIssueEntity::class,
        PayFundedEntity::class,
        PayParkedEntity::class,
        PayCodeEntity::class,
        DeviceListEntity::class,
        DeviceEntity::class,
        SpareInEntity::class,
        SpareOutEntity::class,
        OwnDeviceEntity::class,
        SyncOutboxEntity::class,
        PendingUnlinkEntity::class,
        DeviceClosingEntity::class,
        SyncRevEntity::class,
        DiagEventEntity::class,
    ],
    version = 38,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {

    /**
     * Provides access to message-related database operations.
     */
    abstract fun messageDao(): MessageDao

    /**
     * Provides access to conversation-related database operations.
     */
    abstract fun conversationDao(): ConversationDao

    /**
     * Provides access to contact-related database operations.
     */
    abstract fun contactDao(): ContactDao

    /**
     * Provides access to the inbound journal.
     */
    abstract fun inboxJournalDao(): InboxJournalDao

    /**
     * Provides access to the incoming connection invitations waiting for an answer.
     */
    abstract fun pendingInvitationDao(): PendingInvitationDao

    /**
     * Provides access to group invite operations.
     */
    abstract fun groupInviteDao(): GroupInviteDao

    /**
     * Provides access to group member operations.
     */
    abstract fun groupMemberDao(): GroupMemberDao

    /**
     * Provides access to the group roster outbox.
     */
    abstract fun groupRosterOutboxDao(): GroupRosterOutboxDao

    /**
     * Provides access to the group leave outbox.
     */
    abstract fun groupLeaveOutboxDao(): GroupLeaveOutboxDao

    /**
     * Provides access to the `chat-delete` requests owed to the peers of deleted chats.
     */
    abstract fun chatDeleteOutboxDao(): ChatDeleteOutboxDao

    /**
     * Provides access to the group remove outbox.
     */
    abstract fun groupRemoveOutboxDao(): GroupRemoveOutboxDao

    /**
     * Provides access to the invite answer outbox.
     */
    abstract fun groupInviteAnswerOutboxDao(): GroupInviteAnswerOutboxDao

    /**
     * Provides access to the removals waiting for the group's creator to be known.
     */
    abstract fun groupPendingRemovalDao(): GroupPendingRemovalDao

    abstract fun groupPendingFrameDao(): GroupPendingFrameDao

    /**
     * Provides access to our ended group memberships.
     */
    abstract fun endedGroupMembershipDao(): EndedGroupMembershipDao

    /**
     * Provides access to attachment items and their previews.
     */
    abstract fun attachmentDao(): AttachmentDao

    /**
     * Provides access to what each whistle thread's organisation takes from the source.
     */
    abstract fun whistleFeaturesDao(): WhistleFeaturesDao

    /**
     * Provides access to the mailboxes of the maximum anonymity mode.
     */
    abstract fun mailboxDao(): MailboxDao

    /**
     * Provides access to the pairwise Olm accounts, sessions and pinned peer identity keys.
     */
    abstract fun ratchetDao(): RatchetDao

    /**
     * Provides access to the device lists, devices, spare bundles, own devices and the sync outbox.
     */
    abstract fun deviceDao(): DeviceDao

    /**
     * Provides access to the diagnostic log.
     */
    abstract fun diagEventDao(): DiagEventDao

    /**
     * Provides access to the control frames still owed to a recipient.
     */
    abstract fun messageControlOutboxDao(): MessageControlOutboxDao

    /**
     * Provides access to the salted tag of the secret code that reveals the hidden chats.
     */
    abstract fun hiddenCodeDao(): HiddenCodeDao

    /**
     * Provides access to the subscription wallet.
     */
    abstract fun payDao(): PayDao

    /**
     * Provides access to the display name, avatar and mediator DID.
     */
    abstract fun accountDao(): AccountDao

    /**
     * Provides access to the profile pictures.
     */
    abstract fun avatarDao(): AvatarDao

    /**
     * Provides access to the pictures the user gave contacts.
     */
    abstract fun contactPictureDao(): ContactPictureDao

    /**
     * Provides access to the call log and the `call_seen` dedupe set.
     */
    abstract fun callDao(): CallDao

    /**
     * Provides access to the group calls of the group chats.
     */
    abstract fun groupCallDao(): GroupCallDao

    /**
     * Provides access to the ring keys members' DIDs handed us.
     */
    abstract fun groupRingKeyDao(): GroupRingKeyDao
}
