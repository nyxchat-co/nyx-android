package com.nyx.nyxchat.domain.push.usecase

import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** Whether a UnifiedPush app is installed, now and each time one is installed or removed. */
class ObserveDistributorInstalledUseCase
@Inject
constructor(
    private val repository: BackgroundDeliverySettingRepository,
) {
    operator fun invoke(): Flow<Boolean> = repository.observeDistributorInstalled()
}
