package com.nyx.nyxchat.domain.push

import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/** What the use cases read of how the closed app is woken: every answer a field the test sets. */
class FakeBackgroundDeliverySettingRepository : BackgroundDeliverySettingRepository {
    var deliveryPossible = true
    var googlePush = GooglePush.AVAILABLE
    var on = true
    var batteryRestricted = false
    var batteryFailure: Exception? = null
    val distributorInstalled = MutableStateFlow(true)

    override suspend fun isDeliveryPossible() = deliveryPossible

    override suspend fun googlePush() = googlePush

    override suspend fun isBatteryRestricted() = batteryFailure?.let { throw it } ?: batteryRestricted

    override suspend fun isOn() = on

    override fun observeDistributorInstalled(): Flow<Boolean> = distributorInstalled

    override val turnedOn: Flow<Unit> = emptyFlow()
}
