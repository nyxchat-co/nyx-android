package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant

/**
 * The TURN servers of a PeerConnection, built only from a grant that passed [TurnUrlFilter], so
 * it can hold no STUN URL. The rest of the configuration is the fixed relay-only policy of
 * `docs/protocols/calls.md`, "Media", which the adapter maps it onto: relay transport policy, max-bundle, rtcp-mux
 * required, Unified Plan, a candidate pool of 0, continual gathering, the secure TLS policy and
 * the AES-GCM SRTP suites.
 *
 * Credentials live in memory for the life of the call. [toString] shows counts only.
 */
class RelayPeerConfig private constructor(val servers: List<IceServer>) {

    override fun toString(): String = "RelayPeerConfig(servers=${servers.size}, urls=${servers.sumOf { it.urls.size }})"

    companion object {
        /** The configuration for [grant] after [TurnUrlFilter], or null when no TURN URL is left: the call then fails. */
        fun from(grant: IceServersGrant): RelayPeerConfig? = TurnUrlFilter.filter(grant).servers.takeIf { it.isNotEmpty() }?.let(::RelayPeerConfig)
    }
}
