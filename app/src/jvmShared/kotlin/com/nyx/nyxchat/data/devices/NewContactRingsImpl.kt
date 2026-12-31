package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.devices.NewContactRings
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/** [NewContactRings] over the sync outbox and the book of ring tokens: the chat goes to the linked devices, with the tokens of every device of the new contact. */
@Singleton
class NewContactRingsImpl @Inject constructor(
    private val conversations: ConversationDao,
    private val devices: DeviceDao,
    private val directory: DeviceDirectory,
    private val rings: dagger.Lazy<RingTokens>,
    private val sync: dagger.Lazy<SentSync>,
) : NewContactRings {

    override suspend fun contactActive(conversationId: String) {
        try {
            if (devices.ownDevices().isEmpty() || !directory.isMain()) return
            sync.get().chatMade()
            val chat = conversations.getConversationById(conversationId)?.let(ConversationMapper::toDomainModel) ?: return
            val own = chat.participants.firstOrNull { it.isCurrentUser }?.userId ?: return
            val peer = chat.participants.firstOrNull { !it.isCurrentUser }?.userId ?: return
            rings.get().give(own, directory.fanOut(listOf(peer)).keys.toList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The contact is made either way; a missing token is given again when the contact's list changes
            Logger.w("RING_TOKENS", "Ring tokens of a new contact were not given: ${e.javaClass.simpleName}")
        }
    }
}
