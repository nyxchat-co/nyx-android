package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ContactFace
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity
import com.nyx.nyxchat.data.local.database.mapper.ContactMapper
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.model.ContactGroup
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.search.SearchText
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of ContactRepository using Room database.
 * Provides contact data from encrypted local storage with selection state management.
 */
@Singleton
class ContactRepositoryImpl internal constructor(
    private val contactDao: ContactDao,
    private val conversationDao: ConversationDao,
    private val contactPictures: ContactPictureDao,
    private val transaction: DatabaseTransactionRunner,
    private val clock: () -> Long,
) : ContactRepository {

    @Inject
    constructor(
        contactDao: ContactDao,
        conversationDao: ConversationDao,
        contactPictures: ContactPictureDao,
        transaction: DatabaseTransactionRunner,
    ) : this(contactDao, conversationDao, contactPictures, transaction, System::currentTimeMillis)

    companion object {
        private const val TAG = "ContactRepository"

        /**
         * Grouping bucket for a contact whose name is missing entirely.
         *
         * The alphabetical grouping keys off the first character, so an empty name would take the
         * whole Contacts tab down with it.
         */
        private const val UNGROUPED_LETTER = "#"
    }

    // In-memory storage for contact selection state
    private val selectedContactIds = mutableSetOf<String>()

    override suspend fun getAllContactsGrouped(): List<ContactGroup> {
        val faces = facesById()
        val contactEntities = contactDao.getAllContacts().first()

        // Convert to domain models and apply selection state
        val contactsWithSelection = contactEntities.map { entity ->
            ContactMapper.toDomainModelWithSelection(
                entity = entity,
                isSelected = selectedContactIds.contains(entity.id),
                face = faces[entity.id],
            )
        }

        return contactsWithSelection
            .groupBy { it.displayName.firstOrNull()?.uppercaseChar()?.toString() ?: UNGROUPED_LETTER }
            .map { (letter, contacts) ->
                ContactGroup(
                    letter = letter,
                    contacts = contacts.sortedBy { it.displayName },
                )
            }
            .sortedBy { it.letter }
    }

    override suspend fun searchContacts(query: String): List<Contact> {
        // Matched here, not in SQL: SQLite folds the case of ASCII letters only, so "šta" would
        // never find "Šta"; People search matches names the same way
        val matches = SearchText.matcherFor(query)
        val faces = facesById()
        val contactEntities = contactDao.getAllContacts().first()
            .filter { query.isBlank() || matches(it.displayName) || faces[it.id]?.nickname?.let(matches) == true }

        // Convert to domain models and apply selection state
        return contactEntities.map { entity ->
            ContactMapper.toDomainModelWithSelection(
                entity = entity,
                isSelected = selectedContactIds.contains(entity.id),
                face = faces[entity.id],
            )
        }
    }

    override suspend fun toggleContactSelection(contactId: String): Contact {
        val contactEntity = contactDao.getContactById(contactId)
            ?: throw IllegalArgumentException("Contact not found: $contactId")

        // One contact at a time: a chat opens with one person, so a second tap moves the selection
        if (!selectedContactIds.remove(contactId)) {
            selectedContactIds.clear()
            selectedContactIds.add(contactId)
        }

        return ContactMapper.toDomainModelWithSelection(
            entity = contactEntity,
            isSelected = selectedContactIds.contains(contactId),
            face = facesById()[contactId],
        )
    }

    override suspend fun getSelectedContacts(): List<Contact> {
        if (selectedContactIds.isEmpty()) {
            return emptyList()
        }

        val faces = facesById()
        val contactEntities = contactDao.getContactsByIds(selectedContactIds.toList())

        return contactEntities.map { entity ->
            ContactMapper.toDomainModelWithSelection(
                entity = entity,
                isSelected = true,
                face = faces[entity.id],
            )
        }
    }

    override suspend fun clearSelections() {
        selectedContactIds.clear()
    }

    /**
     * The conversation id doubles as the contact id, so re-accepting
     * overwrites the same row rather than adding a second one. `did` is unique-indexed and the
     * insert is REPLACE, so a peer that somehow ends up under a new conversation still leaves one
     * contact behind, not two.
     */
    override suspend fun upsertDirectContact(
        conversationId: String,
        peerDid: String,
        displayName: String,
    ) {
        if (conversationId.isBlank() || peerDid.isBlank()) {
            Logger.w(TAG, "Refusing to store a contact without a conversation and a DID")
            return
        }

        val name = sanitizeName(displayName)
        nameUnnamedPeer(conversationId, peerDid, name)
        contactDao.insertContact(
            ContactEntity(
                id = conversationId,
                displayName = name,
                did = peerDid,
                // The insert replaces the row, and a re-accept must not forget what the user called them
                nickname = contactDao.getContactById(conversationId)?.nickname,
            ),
        )
    }

    /**
     * A chat made by entering a word code starts with a blank peer, since the code names no one and
     * the requester types a nickname for itself, not for the owner. The name in the owner's accept is
     * the first the chat gets, and a profile frame only follows a rename, so it goes into the chat's
     * participant here, where the header and the list read it.
     */
    private suspend fun nameUnnamedPeer(conversationId: String, peerDid: String, name: String) {
        if (name.isBlank()) return
        val entity = conversationDao.getConversationById(conversationId) ?: return
        val participants = ConversationMapper.toDomainModel(entity).participants
        if (participants.none { it.userId == peerDid && !it.isCurrentUser && it.displayName.isBlank() }) return
        val named = participants.map { if (it.userId == peerDid && !it.isCurrentUser) it.copy(displayName = name) else it }
        conversationDao.updateParticipants(conversationId, ConversationMapper.serializeParticipants(named))
    }

    override suspend fun setNickname(conversationId: String, nickname: String) {
        contactDao.setNickname(conversationId, nickname.trim().take(AppConstants.Validation.MAX_NICKNAME_LENGTH).ifEmpty { null })
    }

    override suspend fun setPicture(conversationId: String, jpeg: ByteArray?) {
        transaction {
            if (conversationDao.getConversationById(conversationId)?.type != ConversationType.DIRECT.name) return@transaction
            if (jpeg == null) {
                contactPictures.delete(conversationId)
            } else {
                // Later than the one it replaces whatever the clock says, or the image would be taken from the cache
                val rev = maxOf(clock(), (contactPictures.revOf(conversationId) ?: 0) + 1)
                contactPictures.put(ContactPictureEntity(conversationId, jpeg, rev))
            }
        }
    }

    /** What the chat of each contact shows of them: the picture and the nickname. */
    private suspend fun facesById(): Map<String, ContactFace> = conversationDao.observeVisibleContactFaces().first().associateBy { it.id }

    /**
     * Peer-supplied text on its way into storage: trimmed and bounded to the same length the QR
     * payload allows.
     *
     * A blank name stays blank. Substituting a placeholder would put a made-up name in the user's
     * contact list; the grouping buckets blanks under [UNGROUPED_LETTER] instead.
     */
    private fun sanitizeName(displayName: String): String = DisplayNameSanitizer.cut(displayName.trim(), DisplayNameSanitizer.MAX_CODE_POINTS)
}
