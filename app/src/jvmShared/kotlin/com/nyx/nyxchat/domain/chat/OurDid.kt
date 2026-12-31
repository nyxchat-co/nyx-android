package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.GroupRepository

/** Our DID in [conversation], to send under: the group DID, or the one the user is the participant under; null when it has none. */
internal suspend fun GroupRepository.ourDidIn(conversation: Conversation): String? = when (conversation.type) {
    ConversationType.GROUP -> getOurGroupDid(conversation.id)
    else -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
}
