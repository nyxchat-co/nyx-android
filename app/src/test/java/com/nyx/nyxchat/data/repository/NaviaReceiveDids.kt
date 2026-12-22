package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory

/** A [ReceiveDidFactory] with the mode off: the DID is the one [naviaManager] makes. */
class NaviaReceiveDids(private val naviaManager: NaviaManager) : ReceiveDidFactory {
    override suspend fun create(serviceEndpoint: String, routingKeys: List<String>, conversation: String?, replaces: String?) = naviaManager.generateDid(serviceEndpoint, routingKeys)

    override fun usesMailboxes() = false

    override suspend fun bind(did: String, conversation: String) = Unit

    override suspend fun discard(did: String) = true

    override suspend fun close(did: String) = true
}
