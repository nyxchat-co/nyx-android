package com.nyx.nyxchat.domain.storage.usecase

import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.AutoDeleteResult
import com.nyx.nyxchat.domain.storage.ChatStorageUsage
import com.nyx.nyxchat.domain.storage.ClearChatResult
import com.nyx.nyxchat.domain.storage.FreeSpaceSource
import com.nyx.nyxchat.domain.storage.LowSpacePolicy
import com.nyx.nyxchat.domain.storage.MediaAge
import com.nyx.nyxchat.domain.storage.MediaRemoval
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.storage.StorageRepository
import com.nyx.nyxchat.domain.storage.StorageSettings
import com.nyx.nyxchat.domain.storage.StorageUsage
import com.nyx.nyxchat.domain.storage.StorageWorkScheduler
import javax.inject.Inject

/** Total usage and the per-chat list, for the Storage screen. */
class GetStorageUsageUseCase @Inject constructor(private val repository: StorageRepository) {
    suspend operator fun invoke(): StorageUsage = StorageUsage(repository.totals(), repository.chatUsages())
}

/** One chat's usage, for its detail view; null when the chat is gone. */
class GetChatStorageUsageUseCase @Inject constructor(private val repository: StorageRepository) {
    suspend operator fun invoke(conversationId: String): ChatStorageUsage? = repository.chatUsage(conversationId)
}

/** "Delete media older than...", for every chat or for one. */
class DeleteOldMediaUseCase @Inject constructor(
    private val repository: StorageRepository,
    private val clock: StorageClock,
) {
    suspend operator fun invoke(age: MediaAge, conversationId: String? = null): MediaRemoval = repository.removeMedia(age.cutoff(clock.nowMillis()), conversationId)
}

/** "Clear this chat on this phone". */
class ClearChatOnThisPhoneUseCase @Inject constructor(private val repository: StorageRepository) {
    suspend operator fun invoke(conversationId: String): ClearChatResult = repository.clearChat(conversationId)
}

class GetAutoDeletePeriodUseCase @Inject constructor(private val settings: StorageSettings) {
    operator fun invoke(): AutoDeletePeriod = settings.autoDeletePeriod()
}

class SetAutoDeletePeriodUseCase @Inject constructor(
    private val settings: StorageSettings,
    private val scheduler: StorageWorkScheduler,
) {
    operator fun invoke(period: AutoDeletePeriod) {
        settings.setAutoDeletePeriod(period)
        scheduler.refresh()
    }
}

/** One auto-delete pass; null when the setting is off. The time of the last pass is kept only once a pass ran to the end. */
class RunAutoDeleteUseCase @Inject constructor(
    private val settings: StorageSettings,
    private val repository: StorageRepository,
    private val clock: StorageClock,
) {
    suspend operator fun invoke(): AutoDeleteResult? {
        val now = clock.nowMillis()
        val cutoff = settings.autoDeletePeriod().cutoff(now) ?: return null
        val result = repository.autoDelete(cutoff)
        settings.setLastAutoDeleteAt(now)
        return result
    }
}

/** What the banner says: how much Nyx itself uses. */
data class LowSpaceBanner(val nyxBytes: Long)

/** The banner to show now, or null when there is enough space or the user dismissed it in the last 7 days. */
class GetLowSpaceBannerUseCase @Inject constructor(
    private val space: FreeSpaceSource,
    private val settings: StorageSettings,
    private val repository: StorageRepository,
    private val clock: StorageClock,
) {
    suspend operator fun invoke(): LowSpaceBanner? {
        if (!LowSpacePolicy.isLow(space.freeBytes(), space.totalBytes())) return null
        if (LowSpacePolicy.isDismissed(settings.lowSpaceDismissedAt(), clock.nowMillis())) return null
        return LowSpaceBanner(repository.totals().totalBytes)
    }
}

class DismissLowSpaceBannerUseCase @Inject constructor(
    private val settings: StorageSettings,
    private val clock: StorageClock,
) {
    operator fun invoke() = settings.setLowSpaceDismissedAt(clock.nowMillis())
}
