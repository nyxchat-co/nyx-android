package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.backup.DesktopBackupDatabase
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.openDesktopDatabase
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import com.nyx.nyxchat.domain.devices.ContactRow
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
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
    private val gate = KeyGate()
    private val listening = CompletableDeferred<Unit>()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("nyx-contact-rows").toFile()
        gate.load(UnwrappedKeys(ByteArray(32) { (it + 1).toByte() }, ByteArray(32) { (it + 100).toByte() }))
        gate.open()
        val passphrase = gate.dbPassphrase()
        db = openDesktopDatabase(File(dir, "nyx_encrypted.db"), passphrase)
        passphrase.fill(0)
        contacts = ContactRows(DesktopBackupDatabase(db), OwnRoots(db.conversationDao(), db.groupMemberDao()), db.conversationDao())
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
        assertEquals(emptyList(), contacts.file(listOf(item), fromMain = true))
        assertNull(db.conversationDao().getConversationById(item.conv))
    }

    @Test
    fun `a chat made on the main device is filed once and an item that comes twice changes nothing`() = runBlocking {
        val item = chat("did:peer:ana")

        assertEquals(listOf("did:peer:ana"), contacts.file(listOf(item), fromMain = true))
        assertEquals("Ana", assertNotNull(db.conversationDao().getConversationById("did:peer:ana")).displayName)
        assertEquals(emptyList(), contacts.file(listOf(item), fromMain = true))
    }

    @Test
    fun `an open chat list shows a filed chat at once`() = runBlocking {
        val shown = async(Dispatchers.Default) { withTimeout(10_000) { db.conversationDao().getActiveConversations().onEach { listening.complete(Unit) }.first { it.isNotEmpty() } } }
        listening.await()

        contacts.file(listOf(chat("did:peer:ana")), fromMain = true)

        assertEquals(listOf<String?>("Ana"), shown.await().map { it.displayName })
    }

    @Test
    fun `a group is filed as a group`() = runBlocking {
        assertEquals(listOf("g1"), contacts.file(listOf(chat("g1", LinkItems.KIND_GROUP)), fromMain = true))
        assertEquals("GROUP", assertNotNull(db.conversationDao().getConversationById("g1")).type)
    }

    @Test
    fun `an item whose rows name a column that is not one is dropped and files nothing`() = runBlocking {
        val bad = ContactRow("c1", LinkItems.KIND_DIRECT, "Eve", listOf("""{"t":"conversations","rows":[{"id":"c1","type":"DIRECT","x) VALUES (1); DROP TABLE contacts; --":"y"}]}"""))

        assertEquals(emptyList(), contacts.file(listOf(bad), fromMain = true))
        assertNull(db.conversationDao().getConversationById("c1"))
    }

    @Test
    fun `a group item carries no direct contact row and a table it may not carry is dropped`() = runBlocking {
        val smuggled = ContactRow("g1", LinkItems.KIND_GROUP, "Team", listOf("""{"t":"conversations","rows":[{"id":"g1","type":"GROUP","display_name":"Team"}]}""", """{"t":"messages","rows":[{"id":"m1"}]}"""))

        assertEquals(emptyList(), contacts.file(listOf(smuggled), fromMain = true))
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

    /** The group g1 as its item carries it: joined at [joinedAt] under [did], with Bob in it. */
    private fun membership(did: String, joinedAt: Long): ContactRow {
        val participants = """[{\"userId\":\"$did\",\"displayName\":\"Me\",\"role\":\"MEMBER\",\"joinedAt\":$joinedAt,\"isCurrentUser\":true}]"""
        val member = """"display_name":"M","is_self":%d,"added_at":$joinedAt,"name_rev":0"""
        return ContactRow(
            "g1",
            LinkItems.KIND_GROUP,
            "Team",
            listOf(
                """{"t":"conversations","rows":[{"id":"g1","display_name":"Team","participants":"$participants","unread_count":0,"is_pinned":0,"timestamp":1,"status":"ACTIVE","type":"GROUP"}]}""",
                """{"t":"group_members","rows":[{"group_id":"g1","group_did":"$did",${member.format(1)}},{"group_id":"g1","group_did":"did:bob",${member.format(0)}}]}""",
            ),
        )
    }

    private suspend fun status() = db.conversationDao().getConversationById("g1")?.status

    @Test
    fun `a group left and joined again opens again with our old messages, and a late item of the first membership does not open it`() = runBlocking {
        val first = membership("did:me-1", joinedAt = 100)
        assertEquals(listOf("g1"), contacts.file(listOf(first), fromMain = true))
        db.messageDao().insertMessage(MessageEntity(id = "m1", wireId = "m1", conversationId = "g1", senderId = "did:me-1", content = "hi", timestamp = 110, status = "SENT", type = "TEXT"))
        db.groupMemberDao().deleteCurrentMembersForGroup("g1")
        db.conversationDao().updateStatus("g1", "CLOSED")

        assertEquals(emptyList(), contacts.file(listOf(first), fromMain = true))
        assertEquals("CLOSED", status())
        assertNull(db.groupMemberDao().getSelfMember("g1"))

        assertEquals(listOf("g1"), contacts.file(listOf(membership("did:me-2", joinedAt = 200)), fromMain = true))
        assertEquals("ACTIVE", status())
        assertEquals("did:me-2", db.groupMemberDao().getSelfMember("g1")?.groupDid)
        assertEquals("did:me-2", db.messageDao().getMessageById("m1")?.senderId)

        assertEquals(emptyList(), contacts.file(listOf(first), fromMain = true))
        assertEquals("did:me-2", db.groupMemberDao().getSelfMember("g1")?.groupDid)
    }

    @Test
    fun `a new membership that comes ahead of the leave of the old one takes its place`() = runBlocking {
        contacts.file(listOf(membership("did:me-1", joinedAt = 100)), fromMain = true)

        assertEquals(listOf("g1"), contacts.file(listOf(membership("did:me-2", joinedAt = 200)), fromMain = true))

        assertEquals("did:me-2", db.groupMemberDao().getSelfMember("g1")?.groupDid)
        assertEquals(listOf("did:me-1"), db.endedGroupMembershipDao().getWithKeysEndedBefore(201).map { it.ourGroupDid })
    }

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
            val filed = ContactRows(DesktopBackupDatabase(otherDb), OwnRoots(otherDb.conversationDao(), otherDb.groupMemberDao()), otherDb.conversationDao()).file(read, fromMain = true)

            assertEquals(listOf("c1"), filed)
            assertTrue(otherDb.contactDao().getContactByDid("did:ana") != null)
        } finally {
            otherDb.close()
            otherGate.close()
            other.deleteRecursively()
        }
    }
}
