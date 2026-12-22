package com.nyx.nyxchat.domain.storage

/**
 * What Nyx stores on this phone, and what the user can take off it. Everything here is local:
 * nothing is sent to a peer or to the mediator, and peers keep their own copies.
 */
interface StorageRepository {
    suspend fun totals(): StorageTotals

    /** Every chat that holds a message or a media file, the biggest media first. */
    suspend fun chatUsages(): List<ChatStorageUsage>

    suspend fun chatUsage(conversationId: String): ChatStorageUsage?

    /**
     * Deletes the local files of the finished items of messages older than [olderThan] (of one
     * chat when [conversationId] is set) and keeps every message row. An item whose blob key is
     * kept goes back to `REMOTE`, so a tap downloads it again while the mediator still holds the
     * blob, and ends `EXPIRED` once it does not.
     */
    suspend fun removeMedia(olderThan: Long, conversationId: String? = null): MediaRemoval

    /** Deletes the messages and the media of one chat from this phone; the conversation and the contact stay. */
    suspend fun clearChat(conversationId: String): ClearChatResult

    /** Removes media older than [olderThan] first, then the message rows older than it that nothing else needs. */
    suspend fun autoDelete(olderThan: Long): AutoDeleteResult
}

/** Reads the clock; a port so the banner, the reminder and the auto-delete tests choose the time. */
fun interface StorageClock {
    fun nowMillis(): Long
}

/** What the file system says about the phone's main storage. */
interface FreeSpaceSource {
    fun totalBytes(): Long

    fun freeBytes(): Long
}

/** The settings of auto-delete and of the low-space banner. */
interface StorageSettings {
    fun autoDeletePeriod(): AutoDeletePeriod

    fun setAutoDeletePeriod(period: AutoDeletePeriod)

    /** When the user last dismissed the low-space banner, or null if never. */
    fun lowSpaceDismissedAt(): Long?

    fun setLowSpaceDismissedAt(at: Long)

    /** When an auto-delete pass last ran to the end, or null if never. */
    fun lastAutoDeleteAt(): Long?

    fun setLastAutoDeleteAt(at: Long)
}

/** Schedules the daily auto-delete and the backup reminder's check to match the settings, and cancels what a setting turned off. */
fun interface StorageWorkScheduler {
    fun refresh()
}
