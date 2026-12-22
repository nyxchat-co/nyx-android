package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ContactDaoTest {

    private lateinit var database: TestAppDatabase
    private lateinit var contactDao: ContactDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()

        contactDao = database.contactDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertContact_insertsContactSuccessfully() = runTest {
        // Given
        val contact = createTestContact()

        // When
        contactDao.insertContact(contact)

        // Then
        val retrievedContact = contactDao.getContactById(contact.id)
        assertNotNull(retrievedContact)
        assertEquals(contact.id, retrievedContact?.id)
        assertEquals(contact.displayName, retrievedContact?.displayName)
        assertEquals(contact.did, retrievedContact?.did)
    }

    @Test
    fun insertContact_replacesExistingContactWithSameId() = runTest {
        // Given
        val originalContact = createTestContact(displayName = "Original Name")
        val updatedContact = originalContact.copy(displayName = "Updated Name")

        contactDao.insertContact(originalContact)

        // When
        contactDao.insertContact(updatedContact) // Should replace due to OnConflictStrategy.REPLACE

        // Then
        val retrievedContact = contactDao.getContactById(originalContact.id)
        assertNotNull(retrievedContact)
        assertEquals("Updated Name", retrievedContact?.displayName)
    }

    @Test
    fun getAllContacts_returnsContactsOrderedByDisplayName() = runTest {
        // Clear any existing contacts to ensure test isolation
        database.clearAllTables()

        // Given
        val contactC = createTestContact(id = "contact_c", displayName = "Charlie", did = "did:example:charlie")
        val contactA = createTestContact(id = "contact_a", displayName = "Alice", did = "did:example:alice")
        val contactB = createTestContact(id = "contact_b", displayName = "Bob", did = "did:example:bob")

        contactDao.insertContacts(listOf(contactC, contactA, contactB))

        // When
        val contacts = contactDao.getAllContacts().first()

        // Then
        assertEquals(3, contacts.size)
        assertEquals("Alice", contacts[0].displayName)
        assertEquals("Bob", contacts[1].displayName)
        assertEquals("Charlie", contacts[2].displayName)
    }

    @Test
    fun getContactByDid_findsContactByDid() = runTest {
        // Given
        val contact1 = createTestContact(id = "contact1", did = "did:example:123")
        val contact2 = createTestContact(id = "contact2", did = "did:example:456")

        contactDao.insertContacts(listOf(contact1, contact2))

        // When
        val foundContact = contactDao.getContactByDid("did:example:456")

        // Then
        assertNotNull(foundContact)
        assertEquals("contact2", foundContact?.id)
        assertEquals("did:example:456", foundContact?.did)
    }

    @Test
    fun getContactsByIds_returnsContactsWithSpecifiedIds() = runTest {
        // Clear any existing contacts to ensure test isolation
        database.clearAllTables()

        // Given
        val contact1 = createTestContact(id = "contact1", did = "did:example:contact1")
        val contact2 = createTestContact(id = "contact2", did = "did:example:contact2")
        val contact3 = createTestContact(id = "contact3", did = "did:example:contact3")

        contactDao.insertContacts(listOf(contact1, contact2, contact3))

        // When
        val selectedContacts = contactDao.getContactsByIds(listOf("contact1", "contact3"))

        // Then
        assertEquals(2, selectedContacts.size)
        assertTrue(selectedContacts.any { it.id == "contact1" })
        assertTrue(selectedContacts.any { it.id == "contact3" })
        assertFalse(selectedContacts.any { it.id == "contact2" })
    }

    @Test
    fun getContactsByDids_returnsContactsWithSpecifiedDids() = runTest {
        // Given
        val contact1 = createTestContact(id = "contact1", did = "did:example:111")
        val contact2 = createTestContact(id = "contact2", did = "did:example:222")
        val contact3 = createTestContact(id = "contact3", did = "did:example:333")

        contactDao.insertContacts(listOf(contact1, contact2, contact3))

        // When
        val selectedContacts = contactDao.getContactsByDids(listOf("did:example:111", "did:example:333"))

        // Then
        assertEquals(2, selectedContacts.size)
        assertTrue(selectedContacts.any { it.did == "did:example:111" })
        assertTrue(selectedContacts.any { it.did == "did:example:333" })
        assertFalse(selectedContacts.any { it.did == "did:example:222" })
    }

    @Test
    fun contactExistsByDid_returnsTrueWhenContactExists() = runTest {
        // Given
        val contact = createTestContact(did = "did:example:exists")
        contactDao.insertContact(contact)

        // When & Then
        assertTrue(contactDao.contactExistsByDid("did:example:exists"))
        assertFalse(contactDao.contactExistsByDid("did:example:notexists"))
    }

    @Test
    fun getContactCount_returnsCorrectCount() = runTest {
        // Clear any existing contacts to ensure test isolation
        database.clearAllTables()

        // Given
        assertEquals(0, contactDao.getContactCount()) // Initially empty

        val contacts = listOf(
            createTestContact(id = "contact1", did = "did:example:count1"),
            createTestContact(id = "contact2", did = "did:example:count2"),
            createTestContact(id = "contact3", did = "did:example:count3"),
        )
        contactDao.insertContacts(contacts)

        // When & Then
        assertEquals(3, contactDao.getContactCount())
    }

    @Test
    fun deleteContactByDid_removesContactWithSpecificDid() = runTest {
        // Given
        val contact1 = createTestContact(id = "contact1", did = "did:example:delete")
        val contact2 = createTestContact(id = "contact2", did = "did:example:keep")

        contactDao.insertContacts(listOf(contact1, contact2))

        // Verify both contacts exist
        assertEquals(2, contactDao.getContactCount())

        // When
        contactDao.deleteContactByDid("did:example:delete")

        // Then
        assertEquals(1, contactDao.getContactCount())
        assertNull(contactDao.getContactByDid("did:example:delete"))
        assertNotNull(contactDao.getContactByDid("did:example:keep"))
    }

    @Test
    fun updateContact_updatesContactInformation() = runTest {
        // Given
        val originalContact = createTestContact(displayName = "Original Name")
        contactDao.insertContact(originalContact)

        // When
        val updatedContact = originalContact.copy(displayName = "Updated Name")
        contactDao.updateContact(updatedContact)

        // Then
        val retrievedContact = contactDao.getContactById(originalContact.id)
        assertNotNull(retrievedContact)
        assertEquals("Updated Name", retrievedContact?.displayName)
    }

    @Test
    fun deleteContact_removesSpecificContact() = runTest {
        // Clear any existing contacts to ensure test isolation
        database.clearAllTables()

        // Given
        val contact1 = createTestContact(id = "contact1", did = "did:example:delete1")
        val contact2 = createTestContact(id = "contact2", did = "did:example:delete2")

        contactDao.insertContacts(listOf(contact1, contact2))

        // Verify both contacts exist
        assertEquals(2, contactDao.getContactCount())

        // When
        contactDao.deleteContact(contact1)

        // Then
        assertEquals(1, contactDao.getContactCount())
        assertNull(contactDao.getContactById("contact1"))
        assertNotNull(contactDao.getContactById("contact2"))
    }

    @Test
    fun uniqueDidConstraint_preventsInsertionOfDuplicateDids() = runTest {
        // Given
        val contact1 = createTestContact(id = "contact1", did = "did:example:duplicate")
        val contact2 = createTestContact(id = "contact2", did = "did:example:duplicate")

        contactDao.insertContact(contact1)

        // When & Then
        try {
            contactDao.insertContact(contact2) // This should replace contact1 due to unique constraint and REPLACE strategy

            // Verify that contact1 was replaced by contact2
            val retrievedContact = contactDao.getContactByDid("did:example:duplicate")
            assertEquals("contact2", retrievedContact?.id)
            assertEquals(1, contactDao.getContactCount()) // Should still be 1, not 2
        } catch (e: Exception) {
            fail("Expected REPLACE strategy to handle DID conflict, but got exception: ${e.message}")
        }
    }

    // Helper method
    private fun createTestContact(
        id: String = "test_contact",
        displayName: String = "Test Contact",
        did: String = "did:example:test",
    ): ContactEntity = ContactEntity(
        id = id,
        displayName = displayName,
        did = did,
    )
}
