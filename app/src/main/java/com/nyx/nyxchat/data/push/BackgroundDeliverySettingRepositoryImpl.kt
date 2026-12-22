package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * [BackgroundDeliverySettingRepository] over [BackgroundDeliveryAvailability], the UnifiedPush
 * distributors ([UnifiedPushGateway]) and the push state ([PushStateStore]), which lives
 * in `noBackupFilesDir/push/` (R2). No backup and no device transfer carries that directory, and
 * reading it needs no PIN and no Navia or SQLCipher key. [PushRegistrar] moves it, and says so
 * through [signal] when it turns push back on. Constructing this class
 * touches no file.
 */
class BackgroundDeliverySettingRepositoryImpl
@Inject
constructor(
    private val availability: BackgroundDeliveryAvailability,
    private val gateway: UnifiedPushGateway,
    private val store: PushStateStore,
    private val signal: BackgroundDeliverySwitchSignal,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : BackgroundDeliverySettingRepository {
    override val turnedOn: Flow<Unit> = signal.turnedOn

    override suspend fun isDeliveryPossible(): Boolean = withContext(ioDispatcher) {
        !availability.isGone() || hasEligibleDistributor()
    }

    override suspend fun googlePush(): GooglePush = withContext(ioDispatcher) { availability.googlePush() }

    override fun observeDistributorInstalled(): Flow<Boolean> = gateway.distributorsChanged
        .onStart { emit(Unit) }
        .map { hasEligibleDistributor() }
        .flowOn(ioDispatcher)
        .distinctUntilChanged()

    override suspend fun isBatteryRestricted(): Boolean = withContext(ioDispatcher) { !availability.isBatteryExempt() }

    override suspend fun isOn(): Boolean = withContext(ioDispatcher) { store.read().on }

    private fun hasEligibleDistributor(): Boolean = gateway.distributors().any { it !in store.read().declinedDistributors }
}
