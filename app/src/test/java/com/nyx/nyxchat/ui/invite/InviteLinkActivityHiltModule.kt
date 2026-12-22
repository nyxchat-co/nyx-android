package com.nyx.nyxchat.ui.invite

import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ChatDeleteOutboxDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteAnswerOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingFrameDao
import com.nyx.nyxchat.data.local.database.dao.GroupPendingRemovalDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.dao.PendingInvitationDao
import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.local.database.dao.WhistleFeaturesDao
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import org.mockito.kotlin.mock

/**
 * The Hilt graph of a unit test holds the whole app, and the database bindings are not part of
 * it there. The invite activity touches none of them, so inert mocks complete the graph.
 */
@Module
@InstallIn(SingletonComponent::class)
object InviteLinkActivityHiltModule {
    @Provides fun attachmentDao(): AttachmentDao = mock()

    @Provides fun endedGroupMembershipDao(): EndedGroupMembershipDao = mock()

    @Provides fun groupInviteAnswerOutboxDao(): GroupInviteAnswerOutboxDao = mock()

    @Provides fun groupInviteDao(): GroupInviteDao = mock()

    @Provides fun groupLeaveOutboxDao(): GroupLeaveOutboxDao = mock()

    @Provides fun chatDeleteOutboxDao(): ChatDeleteOutboxDao = mock()

    @Provides fun groupMemberDao(): GroupMemberDao = mock()

    @Provides fun messageControlOutboxDao(): MessageControlOutboxDao = mock()

    @Provides fun groupPendingRemovalDao(): GroupPendingRemovalDao = mock()

    @Provides fun groupPendingFrameDao(): GroupPendingFrameDao = mock()

    @Provides fun groupRemoveOutboxDao(): GroupRemoveOutboxDao = mock()

    @Provides fun groupRosterOutboxDao(): GroupRosterOutboxDao = mock()

    @Provides fun inboxJournalDao(): InboxJournalDao = mock()

    @Provides fun pendingInvitationDao(): PendingInvitationDao = mock()

    @Provides fun whistleFeaturesDao(): WhistleFeaturesDao = mock()

    @Provides fun ratchetDao(): RatchetDao = mock()

    @Provides fun deviceDao(): DeviceDao = mock()

    @Provides fun transactionRunner(): DatabaseTransactionRunner = mock()
}
