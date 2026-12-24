package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.backup.DesktopBackupDatabase
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.openDesktopDatabase
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.devices.ContactRow
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContactRowsTest {
    private lateinit var dir: File
    private lateinit var db: AppDatabase
    private lateinit var contacts: ContactRows
    private val messages = mock<MessageRepository>()
    private val gate = KeyGate()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("nyx-contact-rows").toFile()
        gate.load(UnwrappedKeys(ByteArray(32) { (it + 1).toByte() }, ByteArray(32) { (it + 100).toByte() }))
        gate.open()
        val passphrase = gate.dbPassphrase()
        db = openDesktopDatabase(File(dir, "nyx_encrypted.db"), passphrase)
        passphrase.fill(0)
        contacts = ContactRows(DesktopBackupDatabase(db), OwnRoots(db.conversationDao(), db.groupMemberDao()), db.conversationDao()) { messages }
    }

    @AfterTest
    fun tearDown() {
        db.close()
        gate.close()
        dir.deleteRecursively()
    }

    private fun fixtureItems(): List<ContactRow> {
        val fixture = JSONObject(File("../app/src/test/resources/sync_v1.json").readText())
        val items = fixture.getJSONObject("sync").getJSONObject("body").getJSONArray("items")
        val contact = (0 until items.length()).map { items.getJSONObject(it) }.first { it.getString("t") == "contact" }
        return checkNotNull(LinkItems.parseContact(SyncItem.Other("contact", contact.toString())))
    }

    private fun chat(id: String, kind: String = LinkItems.KIND_DIRECT): ContactRow {
        val type = if (kind == LinkItems.KIND_GROUP) "GROUP" else "DIRECT"
        return ContactRow(id, kind, "Ana", listOf("""{"t":"conversations","rows":[{"id":"$id","display_name":"Ana","participants":"[]","unread_count":0,"is_pinned":0,"timestamp":1,"status":"ACTIVE","type":"$type"}]}"""))
    }

    @Test
    fun `the contact item of the fixture is read as a direct chat of Ana, and a row short of a required column is not filed`() = runBlocking {
        val item = fixtureItems().single()

        assertEquals(LinkItems.KIND_DIRECT, item.kind)
        assertEquals("Ana", item.name)
        assertEquals(emptyList(), contacts.file(listOf(item)))
        assertNull(db.conversationDao().getConversationById(item.conv))
    }

    @Test
    fun `a chat made on the main device is filed once and an item that comes twice changes nothing`() = runBlocking {
        val item = chat("did:peer:ana")

        assertEquals(listOf("did:peer:ana"), contacts.file(listOf(item)))
        assertEquals("Ana", assertNotNull(db.conversationDao().getConversationById("did:peer:ana")).displayName)
        assertEquals(emptyList(), contacts.file(listOf(item)))
    }

    @Test
    fun `a group is filed as a group`() = runBlocking {
        assertEquals(listOf("g1"), contacts.file(listOf(chat("g1", LinkItems.KIND_GROUP))))
        assertEquals("GROUP", assertNotNull(db.conversationDao().getConversationById("g1")).type)
    }

    @Test
    fun `an item whose rows name a column that is not one is dropped and files nothing`() = runBlocking {
        val bad = ContactRow("c1", LinkItems.KIND_DIRECT, "Eve", listOf("""{"t":"conversations","rows":[{"id":"c1","type":"DIRECT","x) VALUES (1); DROP TABLE contacts; --":"y"}]}"""))

        assertEquals(emptyList(), contacts.file(listOf(bad)))
        assertNull(db.conversationDao().getConversationById("c1"))
    }

    @Test
    fun `a group item carries no direct contact row and a table it may not carry is dropped`() = runBlocking {
        val smuggled = ContactRow("g1", LinkItems.KIND_GROUP, "Team", listOf("""{"t":"conversations","rows":[{"id":"g1","type":"GROUP","display_name":"Team"}]}""", """{"t":"messages","rows":[{"id":"m1"}]}"""))

        assertEquals(emptyList(), contacts.file(listOf(smuggled)))
        assertNull(db.conversationDao().getConversationById("g1"))
    }

    private suspend fun directChat(id: String, peer: String, name: String, at: Long) {
        val conversation = Conversation(
            id = id,
            name = name,
            participants = listOf(
                Participant("me-$id", "Me", null, ParticipantRole.OWNER, at, true),
                Participant(peer, name, null, ParticipantRole.MEMBER, at, false),
            ),
            lastMessage = null,
            unreadCount = 3,
            isPinned = false,
            createdAt = at,
            updatedAt = at,
            type = ConversationType.DIRECT,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        )
        db.conversationDao().insertConversation(
            ConversationMapper.toEntity(conversation).copy(pairSecret = "pair-secret", scanNonce = "nonce", scanIntake = "CAMERA", draftText = "draft", draftReplyToId = "m1", draftAt = at),
        )
        db.contactDao().insertContact(ContactEntity("contact-$id", name, peer))
    }

    private suspend fun readAll() = contacts.chats(null).mapNotNull { contacts.rows(it) }

    private fun tables(row: ContactRow): Map<String, JSONObject> = row.data.map(::JSONObject).associate { it.getString("t") to it.getJSONArray("rows").getJSONObject(0) }

    @Test
    fun `rows of every chat come most recent first, with the contact of a direct chat and none of its secrets`() = runBlocking {
        directChat("c-old", "did:ana", "Ana", at = 100)
        directChat("c-new", "did:ben", "Ben", at = 200)

        val rows = readAll()

        assertEquals(listOf("c-new", "c-old"), rows.map { it.conv })
        val ben = rows.first()
        assertEquals(LinkItems.KIND_DIRECT, ben.kind)
        assertEquals("Ben", ben.name)
        val record = tables(ben)
        assertEquals("did:ben", record.getValue("contacts").getString("did"))
        val conversation = record.getValue("conversations")
        listOf("pair_secret", "scan_nonce", "scan_intake", "draft_text", "draft_reply_to_id", "draft_at").forEach { assertTrue(conversation.isNull(it), it) }
        assertEquals(0, conversation.getInt("unread_count"))
    }

    @Test
    fun `a chat asked for by id is the only one read, and an unknown id reads nothing`() = runBlocking {
        directChat("c1", "did:ana", "Ana", at = 100)
        directChat("c2", "did:ben", "Ben", at = 200)

        assertEquals(listOf("c1"), contacts.chats("c1"))
        assertEquals("c1", contacts.rows("c1")?.conv)
        assertEquals(emptyList(), contacts.chats("missing"))
        assertNull(contacts.rows("missing"))
    }

    @Test
    fun `a group is read with its members and without a contact row`() = runBlocking {
        val group = Conversation("g1", "Team", listOf(Participant("did:me", "Me", null, ParticipantRole.OWNER, 100, true)), null, 0, false, createdAt = 100, updatedAt = 100, type = ConversationType.GROUP, status = ConversationStatus.ACTIVE, avatarUrl = null)
        db.conversationDao().insertConversation(ConversationMapper.toEntity(group))
        db.groupMemberDao().insertMember(GroupMemberEntity("g1", "did:me", "Me", isSelf = true, addedAt = 100))

        val row = readAll().single()

        assertEquals(LinkItems.KIND_GROUP, row.kind)
        assertEquals("Team", row.name)
        assertEquals(setOf("conversations", "group_members"), tables(row).keys)
    }

    @Test
    fun `a chat that is here already is brought back only when it is named with two other DIDs`() = runBlocking {
        directChat("c1", "did:ana", "Ana", at = 100)
        val before = readAll()
        whenever(messages.mendDirectConversation(any(), any(), any(), any())).thenReturn(true)

        assertEquals(emptyList(), contacts.file(before))
        val new = listOf(Participant("me-new", "Me", null, ParticipantRole.OWNER, 100, true), Participant("did:ana-new", "Ana", null, ParticipantRole.MEMBER, 100, false))
        db.conversationDao().updateParticipants("c1", ConversationMapper.serializeParticipants(new))
        val after = readAll()
        db.conversationDao().updateParticipants("c1", ConversationMapper.serializeParticipants(ConversationMapper.deserializeParticipants(before.participants())))

        assertEquals(listOf("c1"), contacts.file(after))
        val fresh = argumentCaptor<String>()
        verify(messages).mendDirectConversation(fresh.capture(), eq("c1"), eq(false), any())
        assertEquals(new.map { it.userId }, ConversationMapper.deserializeParticipants(db.conversationDao().getConversationById(fresh.firstValue)!!.participants).map { it.userId })
    }

    private fun List<ContactRow>.participants(): String = tables(single()).getValue("conversations").getString("participants")

    @Test
    fun `the rows of a chat are filed on another device, which then holds the chat`() = runBlocking {
        directChat("c1", "did:ana", "Ana", at = 100)
        val read = readAll()
        val other = Files.createTempDirectory("nyx-contact-rows-other").toFile()
        val otherGate = KeyGate().apply {
            load(UnwrappedKeys(ByteArray(32) { (it + 3).toByte() }, ByteArray(32) { (it + 90).toByte() }))
            open()
        }
        val otherDb = openDesktopDatabase(File(other, "nyx_encrypted.db"), otherGate.dbPassphrase())
        try {
            val filed = ContactRows(DesktopBackupDatabase(otherDb), OwnRoots(otherDb.conversationDao(), otherDb.groupMemberDao()), otherDb.conversationDao()) { messages }.file(read)

            assertEquals(listOf("c1"), filed)
            assertTrue(otherDb.contactDao().getContactByDid("did:ana") != null)
        } finally {
            otherDb.close()
            otherGate.close()
            other.deleteRecursively()
        }
    }
}
