package com.nyx.nyxchat.data.push.di

import com.nyx.nyxchat.data.push.AndroidPushKeystore
import com.nyx.nyxchat.data.push.BackgroundDeliverySettingRepositoryImpl
import com.nyx.nyxchat.data.push.ConnectorUnifiedPushGateway
import com.nyx.nyxchat.data.push.MediatorPushControl
import com.nyx.nyxchat.data.push.PushControl
import com.nyx.nyxchat.data.push.PushKeystore
import com.nyx.nyxchat.data.push.PushRegistrar
import com.nyx.nyxchat.data.push.UnifiedPushGateway
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.push.repository.DistributorConsentRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Bindings of background delivery. Nothing bound here contacts Firebase or opens a file when it is
 * built, so `AuthenticationStateManager`, which the Application builds at process start, can hold
 * the setting (through the notification permission request), and `NyxMessagingService` and
 * `NyxUnifiedPushService` their wake handler.
 *
 * [PushRegistrationRepository] is the registrar, which reaches the mediator's control client and
 * through it the socket; only post-PIN code holds it, through a use case, and nothing a push entry
 * point builds reaches it (`PrePinInjectionGraphTest`).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PushModule {
    @Binds
    @Singleton
    abstract fun bindBackgroundDeliverySettingRepository(impl: BackgroundDeliverySettingRepositoryImpl): BackgroundDeliverySettingRepository

    @Binds
    abstract fun bindUnifiedPushGateway(impl: ConnectorUnifiedPushGateway): UnifiedPushGateway

    @Binds
    abstract fun bindPushKeystore(impl: AndroidPushKeystore): PushKeystore

    @Binds
    abstract fun bindPushControl(impl: MediatorPushControl): PushControl

    @Binds
    abstract fun bindPushRegistrationRepository(impl: PushRegistrar): PushRegistrationRepository

    @Binds
    abstract fun bindDistributorConsentRepository(impl: PushRegistrar): DistributorConsentRepository
}
