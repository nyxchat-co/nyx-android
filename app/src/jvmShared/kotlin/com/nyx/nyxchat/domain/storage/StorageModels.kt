package com.nyx.nyxchat.domain.storage

import com.nyx.nyxchat.domain.model.ConversationType
import java.util.concurrent.TimeUnit

/** Where Nyx's own bytes sit on this phone. */
data class StorageTotals(
    /** The encrypted message database, its journal files included. */
    val messagesBytes: Long,
    /** The attachment files under the app's private `attachments/` directory. */
    val mediaBytes: Long,
    /** The image and decoder caches, and the plaintext scratch of a preparation in progress. */
    val cacheBytes: Long,
) {
    val totalBytes: Long get() = messagesBytes + mediaBytes + cacheBytes
}

/** What one chat takes on this phone: its message rows and the attachment files its items name. */
data class ChatStorageUsage(
    val conversationId: String,
    val name: String,
    val type: ConversationType,
    val messageCount: Int,
    val mediaBytes: Long,
)

/** Everything the Storage screen shows at once. */
data class StorageUsage(val totals: StorageTotals, val chats: List<ChatStorageUsage>)

/** How old media has to be before "Delete media older than" removes it. */
enum class MediaAge(private val days: Int?) {
    DAYS_30(30),
    DAYS_90(90),
    YEAR_1(365),
    ALL(null),
    ;

    /** Messages sent or received before this instant qualify. */
    fun cutoff(now: Long): Long = days?.let { now - TimeUnit.DAYS.toMillis(it.toLong()) } ?: Long.MAX_VALUE
}

/** How long Nyx keeps messages before it deletes them from this phone on its own. */
enum class AutoDeletePeriod(private val days: Int?) {
    OFF(null),
    DAYS_30(30),
    DAYS_90(90),
    YEAR_1(365),
    ;

    /** The instant before which messages go, or null when nothing is deleted automatically. */
    fun cutoff(now: Long): Long? = days?.let { now - TimeUnit.DAYS.toMillis(it.toLong()) }

    /** Whether this period deletes messages that [other] keeps: any period does against `OFF`. */
    fun deletesMoreThan(other: AutoDeletePeriod): Boolean = days != null && (other.days == null || days < other.days)
}

/** Media files taken off this phone; [bytes] is what they occupied. */
data class MediaRemoval(val items: Int, val bytes: Long)

/** What one auto-delete run removed. */
data class AutoDeleteResult(val media: MediaRemoval, val messages: Int)

/** What "Clear this chat on this phone" removed. */
data class ClearChatResult(val messages: Int, val mediaBytes: Long)
