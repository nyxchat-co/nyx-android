package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for Contact operations in the encrypted local database.
 *
 * Provides CRUD operations and queries for contacts with proper indexing
 * for performance. All operations are suspend functions for async execution.
 */
@Dao
interface ContactDao {

    /**
     * Insert a new contact into the database.
     * Replaces existing contact with same ID if it exists.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContact(contact: ContactEntity)

    /**
     * Insert multiple contacts in a batch operation.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContacts(contacts: List<ContactEntity>)

    /**
     * Update an existing contact.
     */
    @Update
    suspend fun updateContact(contact: ContactEntity)

    /**
     * Delete a contact from the database.
     */
    @Delete
    suspend fun deleteContact(contact: ContactEntity)

    /**
     * Get all contacts ordered by display name, leaving out the contact of a hidden conversation:
     * a contact is filed under its conversation's id, so the row follows the conversation's flag.
     * Returns Flow for reactive updates.
     */
    @Query("SELECT * FROM contacts WHERE id NOT IN (SELECT id FROM conversations WHERE is_hidden = 1) ORDER BY display_name ASC")
    fun getAllContacts(): Flow<List<ContactEntity>>

    /**
     * Get a specific contact by ID.
     */
    @Query("SELECT * FROM contacts WHERE id = :contactId")
    suspend fun getContactById(contactId: String): ContactEntity?

    /**
     * Get a contact by DID (Decentralized Identifier).
     */
    @Query("SELECT * FROM contacts WHERE did = :did")
    suspend fun getContactByDid(did: String): ContactEntity?

    /** Sets the name the contact [id] chose for itself. */
    @Query("UPDATE contacts SET display_name = :displayName WHERE id = :id")
    suspend fun setDisplayName(id: String, displayName: String)

    /** Follows the contact [id], whose chat moved to [did]. Another row holding [did] is of a chat that is gone, and is replaced. */
    @Query("UPDATE OR REPLACE contacts SET did = :did WHERE id = :id")
    suspend fun setDid(id: String, did: String)

    /**
     * Get contacts with specific IDs.
     * Used for getting selected contacts for group chats.
     */
    @Query("SELECT * FROM contacts WHERE id IN (:contactIds) ORDER BY display_name ASC")
    suspend fun getContactsByIds(contactIds: List<String>): List<ContactEntity>

    /**
     * Get contacts by DID list.
     * Used for resolving participants in conversations.
     */
    @Query("SELECT * FROM contacts WHERE did IN (:dids) ORDER BY display_name ASC")
    suspend fun getContactsByDids(dids: List<String>): List<ContactEntity>

    /** Sets the nickname of the contact [id], or clears it with null. */
    @Query("UPDATE contacts SET nickname = :nickname WHERE id = :id")
    suspend fun setNickname(id: String, nickname: String?)

    /** Every nickname the user has given, by contact id. */
    @Query("SELECT id, nickname FROM contacts WHERE nickname IS NOT NULL")
    suspend fun getNicknames(): List<ContactNickname>

    /**
     * Check if contact exists by DID.
     * Used before adding new contacts to avoid duplicates.
     */
    @Query("SELECT COUNT(*) > 0 FROM contacts WHERE did = :did")
    suspend fun contactExistsByDid(did: String): Boolean

    /**
     * Get total contact count.
     */
    @Query("SELECT COUNT(*) FROM contacts")
    suspend fun getContactCount(): Int

    /**
     * Delete contact by DID.
     */
    @Query("DELETE FROM contacts WHERE did = :did")
    suspend fun deleteContactByDid(did: String)

    /**
     * Delete the contact filed under [contactId].
     *
     * A contact's id is the conversation it was derived from, so this is how a deleted
     * conversation takes its contact with it instead of leaving a row that opens nothing.
     */
    @Query("DELETE FROM contacts WHERE id = :contactId")
    suspend fun deleteContactById(contactId: String)
}
