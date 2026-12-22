package com.nyx.nyxchat.domain.invite.model

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import java.util.UUID

/**
 * The PENDING DIRECT conversation for a scanned contact: their DID from the QR code as the
 * peer, and [myDid], our pairwise DID for them, as the current user.
 */
fun pendingDirectConversation(
    peerDid: String,
    myDid: String,
    myName: String,
    contactName: String,
): Conversation {
    val currentTime = System.currentTimeMillis()

    val contactParticipant = Participant(
        userId = peerDid, // Using their DID as userId
        displayName = contactName,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = currentTime,
        isCurrentUser = false,
    )

    val currentUserParticipant = Participant(
        userId = myDid, // Using my DID as userId
        displayName = myName,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = currentTime,
        isCurrentUser = true,
    )

    return Conversation(
        id = UUID.randomUUID().toString(),
        name = null, // Direct conversations don't have names
        participants = listOf(contactParticipant, currentUserParticipant),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = currentTime,
        updatedAt = currentTime,
        type = ConversationType.DIRECT,
        status = ConversationStatus.PENDING, // listed as waiting for the accept, expired after the invite TTL
        avatarUrl = null,
    )
}
