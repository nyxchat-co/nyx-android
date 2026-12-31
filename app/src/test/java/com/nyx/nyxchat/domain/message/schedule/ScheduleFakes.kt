package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.whistle.SentByItself
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** A [ScheduledMessageRepository] over a list, with every claim recorded in order. */
internal class FakeScheduledMessages(vararg initial: Message) : ScheduledMessageRepository {
    val rows = MutableStateFlow(initial.toList())
    val claims = mutableListOf<Pair<String, Long>>()
    var claimFailsFor: Set<String> = emptySet()

    /** The claimed sends that ran marked as nothing the person did by hand. */
    val byItself = mutableListOf<String>()

    /** When set, a send waits on it after its claim: a pass held mid-dispatch. */
    var gate: CompletableDeferred<Unit>? = null

    /** The sends that ran to their end, which a cancelled one never does. */
    val finished = mutableListOf<String>()

    override suspend fun storeScheduled(message: Message): Message {
        rows.value = rows.value + message
        return message
    }

    override suspend fun sendScheduled(messageId: String, at: Long): Message? {
        val row = rows.value.firstOrNull { it.id == messageId && it.status == MessageStatus.SCHEDULED } ?: return null
        if (messageId in claimFailsFor) return null
        claims += messageId to at
        if (currentCoroutineContext()[SentByItself] != null) byItself += messageId
        val sent = row.copy(status = MessageStatus.SENDING, timestamp = at, scheduledAt = null)
        rows.value = rows.value.map { if (it.id == messageId) sent else it }
        gate?.await()
        finished += messageId
        return sent
    }

    override suspend fun dueMessages(now: Long): List<Message> = rows.value
        .filter { it.status == MessageStatus.SCHEDULED && (it.scheduledAt ?: Long.MAX_VALUE) <= now }
        .sortedWith(compareBy<Message> { it.scheduledAt }.thenBy { it.id })

    override fun observeNextScheduledAt(): Flow<Long?> = rows.map { list -> list.filter { it.status == MessageStatus.SCHEDULED }.mapNotNull { it.scheduledAt }.minOrNull() }

    override suspend fun reschedule(messageId: String, at: Long): Boolean {
        val row = rows.value.firstOrNull { it.id == messageId && it.status == MessageStatus.SCHEDULED } ?: return false
        rows.value = rows.value.map { if (it.id == messageId) row.copy(scheduledAt = at, timestamp = at) else it }
        return true
    }

    override suspend fun editText(messageId: String, text: String): Boolean {
        val row = rows.value.firstOrNull { it.id == messageId && it.status == MessageStatus.SCHEDULED } ?: return false
        rows.value = rows.value.map { if (it.id == messageId) row.copy(content = text) else it }
        return true
    }

    override suspend fun cancel(messageId: String): Boolean {
        val row = rows.value.firstOrNull { it.id == messageId && it.status == MessageStatus.SCHEDULED } ?: return false
        rows.value = rows.value - row
        return true
    }
}

/** A [ScheduledSendAlarm] that remembers what it was asked. */
internal class RecordingScheduledAlarm : ScheduledSendAlarm {
    val armed = mutableListOf<Long>()
    var cancels = 0
    var exactCancels = 0

    override fun arm(atEpochMs: Long) {
        armed += atEpochMs
    }

    override fun cancel() {
        cancels++
    }

    override fun cancelExactAlarm() {
        exactCancels++
    }
}

internal fun scheduledMessage(id: String, at: Long, conversationId: String = "c", content: String = "hello") = Message(
    id = id,
    conversationId = conversationId,
    senderId = "me",
    content = content,
    timestamp = at,
    status = MessageStatus.SCHEDULED,
    type = MessageType.TEXT,
    scheduledAt = at,
)
