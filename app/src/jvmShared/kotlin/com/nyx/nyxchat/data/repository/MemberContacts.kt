package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.AvatarRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** What a direct chat says about its contact outside the chat itself: its id, the DID they have in it, their picture and what the user calls them. */
internal data class KnownContact(val chatId: String, val pairwiseDid: String, val picture: AvatarRef?, val nickname: String?) {
    // The nickname is the user's word for a person
    override fun toString(): String = "KnownContact"
}

/**
 * The contact behind each pairwise DID we share a direct chat with, followed live. A hidden chat is left out: a member list, a call or
 * a preview that took a picture, a colour or a nickname from it would show outside the chat that it exists.
 */
internal fun ConversationDao.observeKnownContacts(): Flow<Map<String, KnownContact>> = observeVisibleContactFaces().endOnLock().distinctUntilChanged().map { faces ->
    val contacts = mutableMapOf<String, KnownContact>()
    for (face in faces) {
        ConversationMapper.participantIds(face.participants).forEach { contacts.putIfAbsent(it, KnownContact(face.id, it, face.picture, face.nickname)) }
    }
    contacts
}.flowOn(Dispatchers.Default)

/** The contact behind each group DID that an invite tied to one. */
internal fun ConversationDao.observeMemberContacts(): Flow<Map<String, KnownContact>> = combine(
    observeKnownContacts(),
    observeGroupDidLinks().endOnLock().distinctUntilChanged(),
) { contacts, links ->
    links.mapNotNull { link -> contacts[link.pairwiseDid]?.let { link.groupDid to it } }.toMap()
}.distinctUntilChanged()

/** The nicknames among [this], by the same DIDs. */
internal fun Map<String, KnownContact>.nicknames(): Map<String, String> = mapNotNull { (did, contact) -> contact.nickname?.let { did to it } }.toMap()
