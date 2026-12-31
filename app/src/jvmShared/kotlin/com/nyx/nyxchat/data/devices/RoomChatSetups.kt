package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomChatSetups @Inject constructor(
    private val dao: DeviceDao,
    private val roots: OwnRoots,
    private val directory: DeviceDirectory,
    private val routes: MediatorRouteRepository,
    private val conversations: ConversationDao,
) : ChatSetups {

    override fun observeNotReady(): Flow<Set<String>> = combine(
        routes.privacyLevel,
        dao.observeThisDeviceRoots().endOnLock(),
        // Read for its emissions: a chat that comes, goes or changes is looked at anew
        conversations.getActiveConversationsIncludingHidden().endOnLock(),
    ) { level, mine, _ ->
        if (level != PrivacyLevel.MAXIMUM || directory.isMain()) return@combine emptySet()
        roots.all().filter { it.root !in mine }.mapTo(HashSet()) { it.conversationId }
    }.distinctUntilChanged()

    override fun observe(conversationId: String): Flow<ChatSetup?> = combine(
        routes.privacyLevel,
        dao.observeThisDeviceRoots().endOnLock(),
        dao.observeIsNewChat(conversationId).endOnLock(),
    ) { level, mine, isNew ->
        if (level != PrivacyLevel.MAXIMUM || isNew == null || directory.isMain()) return@combine null
        // Only a chat this device would make a DID for: one that is active, or a group we are in
        val root = roots.rootOfConversation(conversationId)?.takeIf { roots.of(it)?.conversationId == conversationId }
        when {
            root == null || root in mine -> null
            isNew -> ChatSetup.BEING_SET_UP
            else -> ChatSetup.NOT_SET_UP
        }
    }.distinctUntilChanged()
}
