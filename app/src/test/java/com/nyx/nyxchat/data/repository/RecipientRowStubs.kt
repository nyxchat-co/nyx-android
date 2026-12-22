package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.MessageDao
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever

/**
 * Stubs the `message_recipients` statements of a mocked [MessageDao] as a table with no rows
 * (`docs/protocols/groups.md`, "Reliability").
 *
 * A bare mock answers a suspend function with null, which a `List` or `Int` result cannot hold.
 * With these stubs a group message takes its first attempt's path, to every member, and settles
 * from what this attempt's copies did, as before the table existed. The recipient rows themselves
 * are covered against Room in [MessageRepositoryImplRecipientDeliveryTest].
 */
internal suspend fun MessageDao.stubEmptyRecipientRows() {
    whenever(getRecipients(any())).thenReturn(emptyList())
    whenever(getMessagesWithFailedRecipients()).thenReturn(emptyList())
    whenever(getMessagesWithStaleSendingRecipients(any())).thenReturn(emptyList())
    whenever(transitionRecipientStatus(any(), any(), any(), any(), any())).thenReturn(1)
    whenever(failSendingRecipients(any(), any())).thenReturn(0)
    whenever(failStaleSendingRecipients(any(), any(), any())).thenReturn(0)
    // A row whose clock has not started takes the lifetime stamp of a send
    whenever(stampLifetime(any(), anyOrNull())).thenReturn(1)
}
