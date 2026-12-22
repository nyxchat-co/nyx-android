package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.pay.ObserveSubscriptionUseCase
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The facts the main device checks of its own account when a link code is read. */
@Singleton
class AccountLinkEnvironment @Inject constructor(
    private val privacyLevel: ObservePrivacyLevelUseCase,
    private val subscription: ObserveSubscriptionUseCase,
    private val device: LinkDevice,
) : LinkEnvironment {

    override suspend fun level(): PrivacyLevel = privacyLevel().value

    override suspend fun subscribed(): Boolean = !subscription.current().gated

    override fun deviceName(): String = device.name()

    override fun platform(): String = device.platform()

    override fun cacheDirectory(): File = device.cacheDirectory()
}
