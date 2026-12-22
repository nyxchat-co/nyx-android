package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.OwnRoots
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which DIDs a `sync` item of one chat travels between. At Maximum a chat's items go between that chat's own
 * mailboxes of the two devices, so no frame ties two chats together and the link pair carries nothing of any chat.
 */
interface SyncRoutes {

    /** Whether the items of a chat travel on the chat's own mailboxes instead of the link pair. */
    fun perConversation(): Boolean

    /** (our DID, the other device's DID) for [conversationId] between this device and [device], or null while one of the two mailboxes does not exist yet. */
    suspend fun pairOf(device: OwnDeviceEntity, conversationId: String): Pair<String, String>?

    /** The chat a frame from [from] to [to] belongs to when it is one of our devices talking in it, or null. Both name our own root there. */
    suspend fun conversationOf(from: String, to: String): String?

    /** Everything on the link pair, as at the other levels. */
    object LinkPair : SyncRoutes {
        override fun perConversation() = false

        override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String): Pair<String, String>? = null

        override suspend fun conversationOf(from: String, to: String): String? = null
    }
}

@Singleton
class MailboxSyncRoutes @Inject constructor(
    private val mode: MaxAnonymityMode,
    private val dao: DeviceDao,
    private val directory: DeviceDirectory,
    private val roots: OwnRoots,
) : SyncRoutes {

    override fun perConversation(): Boolean = mode.isLevelChosen && mode.isOn()

    override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String): Pair<String, String>? {
        val root = roots.rootOfConversation(conversationId) ?: return null
        if (directory.isMain()) {
            val theirs = dao.devicesOfOwn(device.id).firstOrNull { it.rootDid == root }?.deviceDid ?: return null
            return root to theirs
        }
        // The main device speaks as the root itself
        val ours = dao.thisDeviceOf(root) ?: return null
        return ours to root
    }

    override suspend fun conversationOf(from: String, to: String): String? {
        if (!perConversation() || from != to) return null
        return roots.of(from)?.conversationId
    }
}
