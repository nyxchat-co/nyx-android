package com.nyx.nyxchat.data.push

import javax.inject.Inject

/**
 * [PushTokenClient] of a build with no Firebase. [BackgroundDeliveryAvailability] never lets a
 * registration ask for a token, but the clean-up of a logout still calls the deletes
 * ([PushTokens.deleteAll]), and they must not throw or the clean-up would stay owed.
 */
class NoPushTokenClient @Inject constructor() : PushTokenClient {
    override suspend fun deleteToken() = Unit

    override suspend fun fetchToken(): String = throw IllegalStateException("This build has no Firebase")

    override suspend fun deleteInstallation() = Unit
}
