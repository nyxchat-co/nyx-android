package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.RingTokens
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The devices a call touches (protocol 7.6 and 10.4). Above this a call is between two roots, the DIDs of the chat; here a root is
 * mapped to the device DIDs a signal goes to and comes from. An account of one device answers with the DIDs it was asked about.
 */
interface CallDevices {

    /** The devices that ring for the contact [peerRoot], the root first, then its live linked devices. */
    suspend fun calleeDevices(peerRoot: String): List<String>

    /**
     * The DID this device speaks as for our [ourRoot]: the root on the main device, the device's own DID on a linked one, and
     * null on a linked one that has none under that root yet.
     */
    suspend fun ownDevice(ourRoot: String): String?

    /** The root [did] belongs to, or [did] itself when it is a root or names no live device. */
    suspend fun rootOf(did: String): String

    /** The ring token for [callee] that the main device gave this linked device, or null. */
    suspend fun givenToken(callee: String): ByteArray?

    companion object {
        /** An account of one device on both sides. */
        val None: CallDevices = object : CallDevices {
            override suspend fun calleeDevices(peerRoot: String): List<String> = listOf(peerRoot)

            override suspend fun ownDevice(ourRoot: String): String = ourRoot

            override suspend fun rootOf(did: String): String = did

            override suspend fun givenToken(callee: String): ByteArray? = null
        }
    }
}

@Singleton
class DirectoryCallDevices @Inject constructor(
    private val directory: DeviceDirectory,
    private val tokens: RingTokens,
) : CallDevices {

    override suspend fun calleeDevices(peerRoot: String): List<String> = directory.fanOut(listOf(peerRoot)).keys.toList()

    override suspend fun ownDevice(ourRoot: String): String? = directory.speakingDid(ourRoot)

    override suspend fun rootOf(did: String): String = directory.rootOf(did)

    override suspend fun givenToken(callee: String): ByteArray? = tokens.given(callee)
}
