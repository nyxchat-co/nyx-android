package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.RecentContact
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A person found in the people search looks as the chat list and the member list draw them: same picture, same colour. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RecentContactsRepositoryImplSearchTest {

    private companion object {
        const val GROUP_ID = "group-1"
        const val CHAT = "direct-ana"
        const val ANA_PAIRWISE = "did:key:zAnaPairwise"
        const val ANA_IN_GROUP = "did:key:zAnaGroup"
        const val ANA_IN_GROUP_2 = "did:key:zAnaOtherGroup"
        const val BEN_IN_GROUP = "did:key:zBenGroup"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: RecentContactsRepositoryImpl

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = RecentContactsRepositoryImpl(database.conversationDao(), database.groupMemberDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun person(did: String, name: String) = Participant(did, name, null, ParticipantRole.MEMBER, 0L, false)

    private fun conversation(id: String, type: ConversationType, vararg people: Participant) = ConversationMapper.toEntity(Conversation(id, null, people.toList(), null, 0, false, 0, 0, type, ConversationStatus.ACTIVE, null))

    @Test
    fun `a contact with a photo is found with it, by the direct chat and by the group, and a group only member gets the group's colour`() = runTest {
        database.conversationDao().insertConversation(conversation(CHAT, ConversationType.DIRECT, person(ANA_PAIRWISE, "Ana")).copy(hasAvatar = true, avatarRev = 5))
        database.conversationDao().insertConversation(conversation(GROUP_ID, ConversationType.GROUP, person(ANA_IN_GROUP, "Ana"), person(BEN_IN_GROUP, "Banana")))
        database.groupInviteDao().insertGroupInvite(GroupInviteEntity("i1", GROUP_ID, ANA_PAIRWISE, "did:key:zUs", "nonce", "Ana", 0L, "ACCEPTED", accepterGroupDid = ANA_IN_GROUP))
        for (did in listOf(ANA_IN_GROUP, BEN_IN_GROUP)) database.groupMemberDao().insertMember(GroupMemberEntity(GROUP_ID, did, "Name", addedAt = 0))

        val found = repository.searchPeople("an", 10).first()

        // Ana, met in her own chat and in the group, is one person with the chat's picture and colour
        assertEquals(listOf("Ana", "Banana"), found.map { it.displayName })
        assertEquals(AvatarRef(CHAT, 5), found[0].avatar)
        assertEquals(CHAT, found[0].avatarSeed)
        assertEquals(BEN_IN_GROUP, found[1].avatarSeed)
        assertNull(found[1].avatar)
    }

    private suspend fun givenAnaInTwoGroups() {
        database.conversationDao().insertConversation(conversation(CHAT, ConversationType.DIRECT, person(ANA_PAIRWISE, "Annie")).copy(hasAvatar = true, avatarRev = 5))
        database.contactDao().insertContact(ContactEntity(id = CHAT, displayName = "Annie", did = ANA_PAIRWISE, nickname = "Mum"))
        for ((group, did) in listOf(GROUP_ID to ANA_IN_GROUP, "group-2" to ANA_IN_GROUP_2)) {
            database.conversationDao().insertConversation(conversation(group, ConversationType.GROUP, person(did, "Ana")))
            database.groupInviteDao().insertGroupInvite(GroupInviteEntity("i-$group", group, ANA_PAIRWISE, "did:key:zUs", "nonce-$group", "Ana", 0L, "ACCEPTED", accepterGroupDid = did))
            database.groupMemberDao().insertMember(GroupMemberEntity(group, did, "Ana", addedAt = 0))
        }
    }

    @Test
    fun `a contact found by the groups' name for them is one row with the photo, colour and nickname of their chat`() = runTest {
        givenAnaInTwoGroups()

        val found = repository.searchPeople("ana", 10).first().single()

        assertEquals(AvatarRef(CHAT, 5), found.avatar)
        assertEquals(CHAT, found.avatarSeed)
        assertEquals("Mum", found.displayName)
        assertEquals(ANA_PAIRWISE, found.userId)
    }

    @Test
    fun `a hidden or deleted chat changes no group row and does not fold two of them into one`() = runTest {
        for (gone in listOf<suspend () -> Unit>({ database.conversationDao().setHidden(listOf(CHAT), true) }, { database.conversationDao().deleteConversationById(CHAT) })) {
            givenAnaInTwoGroups()
            gone()

            val found = repository.searchPeople("ana", 10).first()

            assertEquals(setOf(ANA_IN_GROUP, ANA_IN_GROUP_2), found.map { it.avatarSeed }.toSet())
            assertEquals(listOf("Ana", "Ana"), found.map { it.displayName })
            assertEquals(listOf(null, null), found.map { it.avatar })
            assertEquals(emptyList<RecentContact>(), repository.searchPeople("mum", 10).first())
            assertEquals(emptyList<RecentContact>(), repository.getRecentContacts(10).first())
        }
    }
}
