package com.nyx.nyxchat.data.push

import javax.inject.Inject

/**
 * [PushTransportClient] for Google: [PushTokens] over Firebase, available where the build carries a
 * Firebase configuration and Google Play services answers ([BackgroundDeliveryAvailability]).
 *
 * It is the registrar's way to [PushTokens], so what that class's KDoc says of the install's token
 * reset and of contacting Firebase only after a PIN holds for it. Constructing it touches nothing.
 */
class FcmPushTransport
@Inject
constructor(
    private val tokens: PushTokens,
    private val availability: BackgroundDeliveryAvailability,
) : PushTransportClient {
    override val kind: PushTransportKind = PushTransportKind.FCM

    override fun isAvailable(): Boolean = availability.isAvailable()

    override fun isGone(): Boolean = availability.isGone()

    override suspend fun credential(vapid: String?): PushCredential = PushCredential.Fcm(tokens.tokenForRegistration())

    override suspend fun replace(vapid: String?): PushCredential = PushCredential.Fcm(tokens.replaceToken())

    override suspend fun deleteAll() = tokens.deleteAll()
}
