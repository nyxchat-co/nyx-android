package com.nyx.nyxchat.domain.devices

/**
 * The DIDs this install receives on because it is one device of several (protocol 2.7): the link DIDs
 * of its pairs, and on a linked device the DID it minted under each root, which stands where the chat
 * names the root.
 */
interface DeviceReceiveDids {

    /** Our half of every link pair, to be advertised with `wake: []`. */
    suspend fun linkDids(): List<String>

    /**
     * The DIDs this install advertises for the conversation DIDs [dids]. The main device (and an
     * account of one device) speaks as the roots themselves; a linked device speaks as the device DID
     * it minted under each root, and has none to advertise for a root it has not minted one under yet.
     */
    suspend fun speakingAs(dids: List<String>): List<String>

    companion object {
        /** An account of one device. */
        val None: DeviceReceiveDids = object : DeviceReceiveDids {
            override suspend fun linkDids(): List<String> = emptyList()

            override suspend fun speakingAs(dids: List<String>): List<String> = dids
        }
    }
}

/** Tells the main device that this linked device is leaving the account of its own choice (`sync left`, protocol 7.7). The main device has nobody to tell. */
fun interface LeftNotice {

    suspend fun send()

    companion object {
        val None = LeftNotice { }
    }
}

/** Tells the other devices of the account that it is being deleted (`sync account-delete`, protocol 7.7). Only the main device has any to tell. */
fun interface AccountDeleteNotice {

    suspend fun send()

    companion object {
        val None = AccountDeleteNotice { }
    }
}
