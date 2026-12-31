package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ContactFace
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.domain.model.AvatarRef
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [ContactRepositoryImpl].
 *
 * The contacts table is written when a connection goes live; these tests pin that write and how
 * the Contacts tab reads it.
 */
class ContactRepositoryImplTest {

    private companion object {
        const val CONVERSATION_ID = "conversation-uuid-1"
        const val GROUP_ID = "group-uuid-1"
        const val BOB_DID = "did:key:zBobPairwise000000000"
        const val CAROL_DID = "did:key:zCarolPairwise0000000"
    }

    private var faces = emptyList<ContactFace>()

    private val contactDao: ContactDao = mock()

    private val conversationDao: ConversationDao = mock {
        on { observeVisibleContactFaces() } doAnswer { flowOf(faces) }
    }

    private fun repository() = ContactRepositoryImpl(contactDao, conversationDao, mock(), mock())

    @Test
    fun `should file a new contact under the conversation it came from`() = runTest {
        // When
        repository().upsertDirectContact(
            conversationId = CONVERSATION_ID,
            peerDid = BOB_DID,
            displayName = "Bob",
        )

        // Then - the contact id is the conversation id, so opening the contact opens that chat
        val stored = argumentCaptor<ContactEntity>()
        verify(contactDao).insertContact(stored.capture())
        assertEquals(CONVERSATION_ID, stored.firstValue.id)
        assertEquals(BOB_DID, stored.firstValue.did)
        assertEquals("Bob", stored.firstValue.displayName)
    }

    @Test
    fun `should refuse a contact with no conversation or no DID`() = runTest {
        // When
        repository().upsertDirectContact(conversationId = "", peerDid = BOB_DID, displayName = "Bob")
        repository().upsertDirectContact(conversationId = CONVERSATION_ID, peerDid = "", displayName = "Bob")

        // Then - a contact with no DID is unreachable, and one with no conversation is unopenable
        verify(contactDao, never()).insertContact(any())
    }

    @Test
    fun `should bound a peer-supplied name on its way into storage`() = runTest {
        // Given - the name arrives from the other device and is rendered in the contact list
        val overlong = "B".repeat(500)

        // When
        repository().upsertDirectContact(CONVERSATION_ID, BOB_DID, overlong)

        // Then
        val stored = argumentCaptor<ContactEntity>()
        verify(contactDao).insertContact(stored.capture())
        assertTrue(stored.firstValue.displayName.length < overlong.length)
    }

    @Test
    fun `should store a blank name as blank rather than inventing one`() = runTest {
        // When
        repository().upsertDirectContact(CONVERSATION_ID, BOB_DID, "   ")

        // Then - a placeholder would show the user a name nobody chose; the grouping buckets
        // blanks instead
        val stored = argumentCaptor<ContactEntity>()
        verify(contactDao).insertContact(stored.capture())
        assertEquals("", stored.firstValue.displayName)
    }

    @Test
    fun `should group a contact with no name instead of crashing on it`() = runTest {
        // Given - grouping reads the first character of the display name
        whenever(contactDao.getAllContacts()).thenReturn(
            flowOf(listOf(ContactEntity(id = CONVERSATION_ID, displayName = "", did = BOB_DID))),
        )

        // When
        val groups = repository().getAllContactsGrouped()

        // Then
        assertEquals(1, groups.size)
        assertEquals(1, groups.first().contacts.size)
    }

    @Test
    fun `should keep one selected contact, the last tapped, and none after the second tap on it`() = runTest {
        whenever(contactDao.getContactById("1")).thenReturn(ContactEntity(id = "1", displayName = "A", did = BOB_DID))
        whenever(contactDao.getContactById("2")).thenReturn(ContactEntity(id = "2", displayName = "B", did = CAROL_DID))
        whenever(contactDao.getContactsByIds(listOf("2"))).thenReturn(listOf(ContactEntity(id = "2", displayName = "B", did = CAROL_DID)))
        val repository = repository()

        repository.toggleContactSelection("1")
        repository.toggleContactSelection("2")
        assertEquals(listOf("2"), repository.getSelectedContacts().map { it.id })

        repository.toggleContactSelection("2")
        assertTrue(repository.getSelectedContacts().isEmpty())
    }

    @Test
    fun `should find a contact by name whatever the case, in any script`() = runTest {
        // Given
        whenever(contactDao.getAllContacts()).thenReturn(
            flowOf(
                listOf(
                    ContactEntity(id = "1", displayName = "Šta Radiš", did = BOB_DID),
                    ContactEntity(id = "2", displayName = "ПРИВЕТ Мир", did = CAROL_DID),
                    ContactEntity(id = "3", displayName = "Unrelated", did = "did:key:zOther"),
                ),
            ),
        )

        // When / Then
        assertEquals(listOf("1"), repository().searchContacts("šta").map { it.id })
        assertEquals(listOf("2"), repository().searchContacts("привет").map { it.id })
        assertEquals(listOf("3"), repository().searchContacts("UNREL").map { it.id })
    }

    @Test
    fun `should read percent and underscore in a contact search as plain characters`() = runTest {
        // Given
        whenever(contactDao.getAllContacts()).thenReturn(
            flowOf(
                listOf(
                    ContactEntity(id = "1", displayName = "100% Real", did = BOB_DID),
                    ContactEntity(id = "2", displayName = "1005 Other", did = CAROL_DID),
                ),
            ),
        )

        // When / Then
        assertEquals(listOf("1"), repository().searchContacts("100%").map { it.id })
    }

    @Test
    fun `should show the picture and the nickname of a contact and find the contact by either name`() = runTest {
        whenever(contactDao.getAllContacts()).thenReturn(
            flowOf(
                listOf(
                    ContactEntity(id = "1", displayName = "Robert", did = BOB_DID),
                    ContactEntity(id = "2", displayName = "Carol", did = CAROL_DID),
                ),
            ),
        )
        faces = listOf(ContactFace("1", "[]", hasAvatar = true, avatarRev = 4, nickname = "Bobby", localRev = null), ContactFace("2", "[]", hasAvatar = false, avatarRev = 0, nickname = null, localRev = null))

        assertEquals(listOf("Bobby" to AvatarRef("1", 4), "Carol" to null), repository().searchContacts("").map { it.displayName to it.avatar })
        assertEquals(listOf("1"), repository().searchContacts("bobby").map { it.id })
        assertEquals(listOf("1"), repository().searchContacts("robert").map { it.id })
    }

    @Test
    fun `should keep a nickname trimmed and bounded, and clear it when blank`() = runTest {
        val repository = repository()

        repository.setNickname(CONVERSATION_ID, "  Bobby  ")
        repository.setNickname(CONVERSATION_ID, "x".repeat(80))
        repository.setNickname(CONVERSATION_ID, "   ")

        verify(contactDao).setNickname(CONVERSATION_ID, "Bobby")
        verify(contactDao).setNickname(CONVERSATION_ID, "x".repeat(50))
        verify(contactDao).setNickname(CONVERSATION_ID, null)
    }

    @Test
    fun `should keep a nickname when the contact is accepted again`() = runTest {
        whenever(contactDao.getContactById(CONVERSATION_ID)).thenReturn(ContactEntity(CONVERSATION_ID, "Bob", BOB_DID, nickname = "Bobby"))

        repository().upsertDirectContact(CONVERSATION_ID, BOB_DID, "Robert")

        val stored = argumentCaptor<ContactEntity>()
        verify(contactDao).insertContact(stored.capture())
        assertEquals("Bobby", stored.firstValue.nickname)
        assertEquals("Robert", stored.firstValue.displayName)
    }
}
