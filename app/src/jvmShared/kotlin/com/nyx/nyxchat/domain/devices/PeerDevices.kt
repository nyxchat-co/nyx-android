package com.nyx.nyxchat.domain.devices

/**
 * The devices behind the roots a message is addressed to (protocol 2.7). Above the wire a peer is its
 * root; the send paths ask here which DIDs a copy has to go to.
 */
interface PeerDevices {

    /**
     * Each of [roots], in order, followed by its live linked devices, as device DID to root. A root is its own
     * root, so an account of one device answers with [roots] alone.
     */
    suspend fun fanOut(roots: List<String>): Map<String, String>

    /** The live linked devices of [root], not [root] itself. */
    suspend fun linkedOf(root: String): List<String>

    /** The root of [did]: [did] itself unless it is a live device of another DID. */
    suspend fun rootOf(did: String): String

    /** The DID this install speaks as for our [root]: its own device DID on a linked device, [root] itself otherwise. */
    suspend fun ourDeviceDid(root: String): String = root

    /** Our root this linked device made [did] under, once that root's own signed list names [did]; null on the main device. */
    suspend fun rootNaming(did: String): String? = null

    /** The mediator says [did] is closed. A linked device of a peer is left out until a list of its root is applied. */
    suspend fun closed(did: String) = Unit

    companion object {
        /** No peer has a linked device. */
        val None: PeerDevices = object : PeerDevices {
            override suspend fun fanOut(roots: List<String>): Map<String, String> = roots.associateWith { it }

            override suspend fun linkedOf(root: String): List<String> = emptyList()

            override suspend fun rootOf(did: String): String = did
        }
    }
}
