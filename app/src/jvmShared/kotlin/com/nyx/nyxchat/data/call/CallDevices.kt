package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.RingTokens
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxDids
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

    /**
     * Whether this device may take part in a call of the chat of [ourRoot] from [wireDid], the DID it speaks as there. At Maximum, its
     * own or the one the main device told, a linked device does only from a mailbox of its own: it rings with the chat's ring token,
     * and from any other DID that token ties the chat's mailbox to the account. A DID or a level that cannot be told is none.
     */
    suspend fun mayCall(ourRoot: String, wireDid: String): Boolean = true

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
    private val mode: MaxAnonymityMode,
    private val mailboxes: dagger.Lazy<MailboxDids>,
    private val mainLevel: dagger.Lazy<MainDeviceLevel>,
) : CallDevices {

    override suspend fun calleeDevices(peerRoot: String): List<String> = directory.fanOut(listOf(peerRoot)).keys.toList()

    override suspend fun ownDevice(ourRoot: String): String? = directory.speakingDid(ourRoot)

    override suspend fun rootOf(did: String): String = directory.rootOf(did)

    override suspend fun givenToken(callee: String): ByteArray? = tokens.given(callee)

    override suspend fun mayCall(ourRoot: String, wireDid: String): Boolean = wireDid == ourRoot || !atMaximum() || mailboxes.get().isMailbox(wireDid)

    /** The main device's level too: a raise it told that failed here leaves this device's own level below it. */
    private fun atMaximum() = mode.isOn() || mainLevel.get().level == PrivacyLevel.MAXIMUM
}
