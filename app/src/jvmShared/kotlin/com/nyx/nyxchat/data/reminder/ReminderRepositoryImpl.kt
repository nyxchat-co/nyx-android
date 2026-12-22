package com.nyx.nyxchat.data.reminder

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.reminder.NoteReminder
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import com.nyx.nyxchat.domain.reminder.ReminderRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** [ReminderRepository] over Room. */
@Singleton
class ReminderRepositoryImpl @Inject constructor(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
) : ReminderRepository {

    override fun observeReminders(): Flow<List<NoteReminder>> = messageDao.observeReminders().endOnLock().map { rows ->
        rows.map { NoteReminder(it.id, Reminder(it.remindAt, ReminderRepeat.fromWire(it.repeat))) }
    }.distinctUntilChanged()

    override fun observeMutedUntil(): Flow<Long?> = conversationDao.observeNoteToSelfMutedUntil().endOnLock().distinctUntilChanged()

    override fun observeHidden(): Flow<Boolean> = conversationDao.observeNoteToSelfHidden().endOnLock().map { it == true }.distinctUntilChanged()

    override suspend fun set(messageId: String, reminder: Reminder): Boolean = messageDao.setReminder(messageId, reminder.at, reminder.repeat.wire) > 0

    override suspend fun clear(messageId: String) = messageDao.clearReminder(messageId)
}
