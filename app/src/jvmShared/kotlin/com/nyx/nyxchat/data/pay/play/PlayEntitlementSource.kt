package com.nyx.nyxchat.data.pay.play

import com.nyx.nyxchat.domain.pay.Credential
import com.nyx.nyxchat.domain.pay.EntitlementSource
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.pay.credentialsOf
import javax.inject.Inject
import javax.inject.Singleton

/** The Play purchases of the account as credentials of kind `play`. Play is asked every time and nothing is stored. */
@Singleton
class PlayEntitlementSource @Inject constructor(private val store: PlayStore) : EntitlementSource {
    override suspend fun credentials(): List<Credential> = credentialsOf(store.holdings().orEmpty())
}
