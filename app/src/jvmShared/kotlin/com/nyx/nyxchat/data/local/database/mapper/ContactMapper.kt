package com.nyx.nyxchat.data.local.database.mapper

import com.nyx.nyxchat.data.local.database.dao.ContactFace
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.domain.model.Contact

/**
 * Mapper for converting between ContactEntity and Contact domain model.
 *
 * Simple mapper as Contact model is straightforward with no complex nested objects.
 */
object ContactMapper {

    /**
     * Convert ContactEntity to domain Contact model.
     */
    fun toDomainModel(entity: ContactEntity): Contact = Contact(
        id = entity.id,
        displayName = entity.displayName,
        avatarUrl = null, // Avatars handled separately via encrypted storage
        isSelected = false, // Selection state is UI-only, not persisted
    )

    /**
     * Convert domain Contact model to ContactEntity.
     */
    fun toEntity(contact: Contact, did: String): ContactEntity = ContactEntity(
        id = contact.id,
        displayName = contact.displayName,
        did = did,
    )

    /**
     * Convert multiple entities to domain models.
     */
    fun toDomainModels(entities: List<ContactEntity>): List<Contact> = entities.map { toDomainModel(it) }

    /**
     * Convert multiple domain models to entities.
     * Note: This requires DIDs to be provided separately as they're not in the domain model.
     */
    fun toEntities(contacts: List<Contact>, dids: List<String>): List<ContactEntity> {
        require(contacts.size == dids.size) { "Contacts and DIDs lists must have the same size" }

        return contacts.mapIndexed { index, contact ->
            toEntity(contact, dids[index])
        }
    }

    /**
     * Convert ContactEntity to domain Contact with selection state, with what its chat shows of the person.
     */
    fun toDomainModelWithSelection(entity: ContactEntity, isSelected: Boolean, face: ContactFace?): Contact = Contact(
        id = entity.id,
        displayName = face?.nickname ?: entity.displayName,
        avatarUrl = null,
        avatar = face?.picture,
        isSelected = isSelected,
    )
}
