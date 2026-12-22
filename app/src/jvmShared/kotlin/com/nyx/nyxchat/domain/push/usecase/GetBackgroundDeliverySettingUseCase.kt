package com.nyx.nyxchat.domain.push.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.push.model.BackgroundDeliverySetting
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import javax.inject.Inject

/** Reads whether this phone can wake Nyx while it is closed, and whether the system may freeze it. */
class GetBackgroundDeliverySettingUseCase
@Inject
constructor(
    private val repository: BackgroundDeliverySettingRepository,
) : NoParamsUseCase<BackgroundDeliverySetting> {
    override suspend fun invoke(): BackgroundDeliverySetting = BackgroundDeliverySetting(
        deliveryPossible = repository.isDeliveryPossible(),
        googlePush = repository.googlePush(),
        batteryRestricted = repository.isBatteryRestricted(),
    )
}
