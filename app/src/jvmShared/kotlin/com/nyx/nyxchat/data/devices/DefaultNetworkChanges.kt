package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.tor.TorNetwork
import com.nyx.nyxchat.domain.devices.NetworkChanges
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** [NetworkChanges] from the one follower of the default network. */
class DefaultNetworkChanges @Inject constructor(
    private val network: dagger.Lazy<TorNetwork>,
) : NetworkChanges {
    override fun observe(): Flow<Unit> = network.get().changes
}
