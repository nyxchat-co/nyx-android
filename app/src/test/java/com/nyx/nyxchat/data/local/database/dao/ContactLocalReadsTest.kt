package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.ContactLocal
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Every read that names a contact brings the user's picture for them along, with a nickname or a contacts row and without. */
@RunWith(RobolectricTestRunner::class)
class ContactLocalReadsTest {
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
    private val dao = database.conversationDao()

    @After
    fun tearDown() = database.close()

    private suspend fun chat(id: String) = dao.insertConversation(
        ConversationMapper.toEntity(Conversation(id, "Ana", emptyList(), null, 0, false, 0, 0, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)),
    )

    @Test
    fun `should read the nickname and the picture's revision, each with or without the other`() = runTest {
        listOf("both", "name", "picture", "neither").forEach { chat(it) }
        database.contactDao().insertContact(ContactEntity(id = "both", displayName = "Ana", did = "did:peer:both", nickname = "Mum"))
        database.contactDao().insertContact(ContactEntity(id = "name", displayName = "Ana", did = "did:peer:name", nickname = "Dad"))
        database.contactDao().insertContact(ContactEntity(id = "neither", displayName = "Ana", did = "did:peer:neither"))
        database.contactPictureDao().put(ContactPictureEntity("both", byteArrayOf(1), rev = 7))
        database.contactPictureDao().put(ContactPictureEntity("picture", byteArrayOf(2), rev = 8))
        val expected = mapOf("both" to ContactLocal("Mum", 7), "name" to ContactLocal("Dad"), "picture" to ContactLocal(pictureRev = 8))

        assertEquals(expected, dao.observeLocals().first().byChat())
        assertEquals(expected + ("neither" to ContactLocal()), listOf("both", "name", "picture", "neither").associateWith { dao.localOf(it) })
        assertEquals(
            mapOf("both" to AvatarRef("both", 7, local = true), "name" to null, "picture" to AvatarRef("picture", 8, local = true), "neither" to null),
            dao.observeVisibleContactFaces().first().associate { it.id to it.picture },
        )
    }
}
