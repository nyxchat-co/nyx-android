package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.backup.Seed.BOB
import com.nyx.nyxchat.data.backup.Seed.ME
import com.nyx.nyxchat.data.devices.LinkedPairSecrets
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** The archive end to end: an old phone's state out, a fresh phone's state in. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class BackupArchiveTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var source: BackupKit
    private lateinit var target: BackupKit

    private val carriedPrefs = BackupPrefs(
        strings = mapOf(
            "display_name" to "Alice",
            "avatar" to "avatar-data",
            "language_code" to "sr",
            "theme_mode" to "LIGHT",
            "my_did_for_mediator" to ME,
            "voice_playback_speed" to "1.5",
            "link_previews_enabled" to "false",
            "default_chat_timer_secs" to "86400",
            "auto_download_rule_direct_image" to "WIFI",
        ),
        longs = mapOf("app_lock_timeout_ms" to 60_000L),
        bools = mapOf("biometrics_enabled" to true),
    )

    @Before
    fun setUp() {
        source = BackupKit(tmp.newFolder("src"), prefs = FakePrefsStore(carriedPrefs), epoch = FakeDeviceEpoch(1_799_999_000_000L))
        target = BackupKit(tmp.newFolder("dst"))
    }

    @After
    fun tearDown() {
        source.close()
        target.close()
    }

    private suspend fun backup(includeMedia: Boolean = true, key: BackupKeySource = BackupKit.passphrase(), progress: (BackupProgress) -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream()
        source.exporter().export(out, key, includeMedia, progress)
        return out.toByteArray()
    }

    private suspend fun restore(bytes: ByteArray, key: BackupKeySource = BackupKit.passphrase(), kit: BackupKit = target, progress: (BackupProgress) -> Unit = {}) = kit.importer().restore(ByteArrayInputStream(bytes), key, progress)

    private suspend fun restoreFailure(bytes: ByteArray, key: BackupKeySource = BackupKit.passphrase()): BackupFailure {
        try {
            restore(bytes, key)
        } catch (e: BackupException) {
            return e.failure
        }
        fail("restore should have failed")
        error("unreachable")
    }

    private fun assertNothingKept(kit: BackupKit = target) {
        for (table in BackupKit.ALL_TABLES) assertEquals("$table is empty", 0L, kit.count(table))
        assertTrue(kit.navia.categories.values.all { it.isEmpty() })
        assertFalse(kit.setupComplete)
        assertTrue(kit.attachmentFiles().isEmpty())
        assertNull(kit.prefs.written)
        assertNull(kit.epoch.value)
        assertNull(kit.history.value)
    }

    // round trip

    @Test
    fun `should restore everything the source held except whistle data`() = runTest {
        Seed.populate(source, whistle = true)
        Seed.naviaStore(source, whistle = true)
        val reference = BackupKit(tmp.newFolder("ref"))
        Seed.populate(reference, whistle = false)

        restore(backup())

        for (table in ExportScope.TABLES.map { it.name }) assertEquals("rows of $table", reference.dump(table), target.dump(table))
        assertEquals(0L, target.count("whistle_features"))
        assertEquals("the inbound journal is not carried", 0L, target.count("inbox_journal"))
        assertEquals("waiting invitations are not carried", 0L, target.count("pending_invitations"))
        assertEquals(reference.attachmentFiles().keys, target.attachmentFiles().keys)
        for ((name, bytes) in reference.attachmentFiles()) assertArrayEquals(bytes, target.attachmentFiles()[name])
        reference.close()
    }

    @Test
    fun `should carry the navia secrets and pending connections of non whistle DIDs and nothing else`() = runTest {
        Seed.populate(source, whistle = true)
        Seed.naviaStore(source, whistle = true)

        restore(backup())

        assertEquals(setOf("$ME#key-1", "$ME#key-2", "did:peer:me-g#key-1", "did:peer:invite#key-1"), target.navia.keys("secret"))
        assertEquals("me-signing", target.navia.text("secret", "$ME#key-1"))
        assertEquals(setOf("nonce-1", "__pending_index"), target.navia.keys("pending_connections"))
        assertEquals(storedForm("{\"entries\":[]}"), target.navia.text("pending_connections", "__pending_index"))
        assertEquals(source.navia.text("pending_connections", "nonce-1"), target.navia.text("pending_connections", "nonce-1"))
        assertTrue(target.navia.keys("pending_whistles").isEmpty())
        assertTrue(target.navia.keys("whistle_accounts").isEmpty())
        assertTrue(target.navia.keys("messages").isEmpty())
    }

    @Test
    fun `should carry the secrets of a link DID, so a restored main device still reaches its linked devices`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        source.put("own_devices", "id" to "d1", "name" to "Tablet", "platform" to "android", "main" to false, "link_our_did" to "did:peer:link-us", "link_peer_did" to "did:peer:link-them")
        source.navia.put("secret", "did:peer:link-us#key-1", "link-signing")

        restore(backup())

        assertEquals("link-signing", target.navia.text("secret", "did:peer:link-us#key-1"))
    }

    @Test
    fun `should stop the export when a whistle account record names no DID`() = runTest {
        Seed.populate(source, whistle = true)
        source.navia.insert("whistle_accounts", "digest", "{\"established\":true}")

        try {
            backup()
            fail("export should have stopped")
        } catch (_: ExportScopeException) {
        }
    }

    @Test
    fun `should write no whistle material anywhere in the archive bytes`() = runTest {
        Seed.populate(source, whistle = true)
        Seed.naviaStore(source, whistle = true)
        // Plain tracing: a stream under a session key of zeros is still ciphertext, so decrypt and search.
        val key = ByteArray(32) { 7 }
        val out = ByteArrayOutputStream()
        source.exporter().export(out, BackupKeySource.Session(key.copyOf()), true) {}
        val opened = source.crypto.decryptingStream(ByteArrayInputStream(out.toByteArray()), BackupKeySource.Session(key.copyOf()))
        val plain = opened.stream.readBytes().toString(Charsets.ISO_8859_1)

        for (marker in listOf(Seed.WHISTLE_ME, Seed.ORG, Seed.OPENER, "secret tip", "c-whistle", "org-1", "whistle-signing", "opener-signing", "org-key", "no row names this one")) {
            assertFalse("$marker leaked", plain.contains(marker))
        }
        assertTrue(plain.contains("hello"))
        // Navia values travel as raw bytes, so a carried secret is searchable too: this guards the search itself.
        assertTrue(plain.contains("me-signing"))
    }

    @Test
    fun `should carry the prefs, reset biometrics, and keep the PIN and setup flag out`() = runTest {
        Seed.populate(source, whistle = false)

        restore(backup())

        val written = target.prefs.written!!
        assertEquals("sr", written.strings["language_code"])
        assertEquals("LIGHT", written.strings["theme_mode"])
        assertEquals(ME, written.strings["my_did_for_mediator"])
        assertEquals("1.5", written.strings["voice_playback_speed"])
        assertEquals("false", written.strings["link_previews_enabled"])
        assertEquals("86400", written.strings["default_chat_timer_secs"])
        assertEquals("WIFI", written.strings["auto_download_rule_direct_image"])
        assertEquals(60_000L, written.longs["app_lock_timeout_ms"])
        assertEquals(false, written.bools["biometrics_enabled"])
        assertEquals("Alice", target.savedProfile!![0])
        assertEquals("avatar-data", target.savedProfile!![1])
        assertEquals(false, target.savedProfile!![2])
        assertTrue(target.setupComplete)
        assertEquals(1, target.clearAllCalls) // the success path clears the temporary onboarding data once
    }

    @Test
    fun `should not carry a key an archive names outside the allow list`() = runTest {
        Seed.populate(source, whistle = false)
        source.prefs.current = carriedPrefs.copy(strings = carriedPrefs.strings + ("pin" to "evil") + ("setup_completed" to "true"))

        // The exporter filters; build the hostile record by hand to test the importer as well.
        val hostile = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                source.crypto.encryptingStream(out, BackupKit.passphrase()).let { enc ->
                    val w = ArchiveWriter(enc)
                    w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":19,\"device_epoch\":0}".toByteArray())
                    w.writeRecord(RecordType.PREFS, "{\"strings\":{\"pin\":\"evil\",\"display_name\":\"A\",\"setup_completed\":\"true\"},\"longs\":{},\"bools\":{}}".toByteArray())
                    w.finish()
                }
            }
        }
        restore(hostile)

        assertNull(target.prefs.written!!.strings["pin"])
        assertNull(target.prefs.written!!.strings["setup_completed"])
    }

    @Test
    fun `should set the device epoch to the larger of now and the archived epoch plus one`() = runTest {
        Seed.populate(source, whistle = false)
        val bytes = backup()

        target.now = 1_800_000_000_000L
        restore(bytes)
        assertEquals(1_800_000_000_000L, target.epoch.value)

        val second = BackupKit(tmp.newFolder("dst2"))
        second.now = 1_799_999_000_000L - 3_600_000L // clock an hour behind the archive
        restore(bytes, kit = second)
        assertEquals(1_799_999_000_001L, second.epoch.value)
        second.close()
    }

    @Test
    fun `should report progress in bytes and records`() = runTest {
        Seed.populate(source, whistle = false)
        val seen = ArrayList<BackupProgress>()
        val bytes = backup(progress = { seen += it })
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.zipWithNext().all { (a, b) -> b.bytes >= a.bytes && b.records >= a.records })
        assertEquals(bytes.size.toLong(), seen.last().bytes)

        val restored = ArrayList<BackupProgress>()
        restore(bytes, progress = { restored += it })
        assertTrue(restored.last().records > 0 && restored.last().bytes > 0)
    }

    @Test
    fun `should round trip through a session key`() = runTest {
        Seed.populate(source, whistle = true)
        val key = ByteArray(32) { (it * 3).toByte() }
        val out = ByteArrayOutputStream()
        source.exporter().export(out, BackupKeySource.Session(key.copyOf()), true) {}

        restore(out.toByteArray(), BackupKeySource.Session(key.copyOf()))

        assertEquals(2L, target.count("conversations"))
    }

    // hidden chats

    @Test
    fun `should keep a hidden conversation hidden and marked unread, and carry no secret code`() = runTest {
        source.put(
            "conversations", "id" to "c-hidden", "display_name" to "Carol", "participants" to BackupKit.participants("did:peer:me-h"),
            "unread_count" to 0, "is_pinned" to false, "timestamp" to 1L, "type" to "DIRECT", "status" to "ACTIVE",
            "is_hidden" to true, "marked_unread" to true,
        )
        source.put(
            "conversations", "id" to "c-shown", "display_name" to "Dave", "participants" to BackupKit.participants("did:peer:me-s"),
            "unread_count" to 0, "is_pinned" to false, "timestamp" to 2L, "type" to "DIRECT", "status" to "ACTIVE",
        )
        source.put("hidden_code", "id" to 0, "salt" to ByteArray(16) { 1 }, "tag" to ByteArray(32) { 2 })

        restore(backup())

        val rows = target.dump("conversations").associateBy { it["id"] }
        assertEquals(1L, rows.getValue("c-hidden")["is_hidden"])
        assertEquals(1L, rows.getValue("c-hidden")["marked_unread"])
        assertEquals(0L, rows.getValue("c-shown")["is_hidden"])
        assertEquals("the secret code stays on its device", 0L, target.count("hidden_code"))
        val visible = target.database.conversationDao().getVisibleConversations().first().map { it.id }
        assertEquals(listOf("c-shown"), visible)
        val hidden = target.database.conversationDao().observeHiddenConversations().first().map { it.id }
        assertEquals(listOf("c-hidden"), hidden)
    }

    @Test
    fun `should carry a draft with the message it replies to`() = runTest {
        source.put(
            "conversations", "id" to "c-draft", "display_name" to "Erin", "participants" to BackupKit.participants("did:peer:me-d"),
            "unread_count" to 0, "is_pinned" to false, "timestamp" to 1L, "type" to "DIRECT", "status" to "ACTIVE",
            "draft_text" to "see you at 6", "draft_reply_to_id" to "m-1", "draft_at" to 42L,
        )

        restore(backup())

        val row = target.dump("conversations").single { it["id"] == "c-draft" }
        assertEquals("see you at 6", row["draft_text"])
        assertEquals("m-1", row["draft_reply_to_id"])
        assertEquals(42L, row["draft_at"])
    }

    // media

    @Test
    fun `should leave media out when it is not included, and settle the items whose file is missing`() = runTest {
        Seed.populate(source, whistle = false)

        restore(backup(includeMedia = false))

        assertTrue(target.attachmentFiles().isEmpty())
        assertEquals(1L, target.count("attachments"))
        val state = target.dump("attachments").single()
        assertEquals("REMOTE", state["transfer_state"])
        assertNull(state["local_file"])
    }

    @Test
    fun `should end a note to self item whose file is missing as expired, not fetchable`() = runTest {
        source.put(
            "conversations", "id" to "c-note", "display_name" to "Note", "participants" to BackupKit.participants("did:peer:me-n"),
            "unread_count" to 0, "is_pinned" to false, "timestamp" to 1L, "type" to "NOTE_TO_SELF", "status" to "ACTIVE",
        )
        source.put(
            "messages", "id" to "n1", "wire_id" to "n1", "conversation_id" to "c-note", "sender_id" to "did:peer:me-n", "wire_sender_id" to "did:peer:me-n",
            "content" to "photo", "timestamp" to 2L, "status" to "SENT", "type" to "ATTACHMENT",
        )
        val (table, columns) = Seed.attachment("att-note", "n1", "c-note", 2L, 0, "AVAILABLE", localFile = "66666666-6666.nyxb", blobId = null)
        source.put(table, *columns)

        restore(backup(includeMedia = false))

        val item = target.dump("attachments").single()
        assertEquals("EXPIRED", item["transfer_state"])
        assertNull(item["local_file"])
    }

    @Test
    fun `should never export a part file, and export only the files a carried row names`() = runTest {
        Seed.populate(source, whistle = true, inFlight = true)
        source.file("44444444-4444.nyxb.part", ByteArray(10))
        source.file("55555555-5555.nyxb") // names no row

        restore(backup())

        assertEquals(setOf("11111111-1111.nyxb", "22222222-2222.nyxb"), target.attachmentFiles().keys)
    }

    // fix-ups

    @Test
    fun `should settle what was in flight`() = runTest {
        Seed.populate(source, whistle = false, inFlight = true)

        restore(backup())

        val messages = target.dump("messages").associateBy { it["id"] }
        assertEquals("FAILED", messages["s1"]!!["status"]) // was SENDING and has a dropped item
        assertEquals("SENT", messages["s2"]!!["status"]) // its file arrived, so the item is kept
        assertEquals("DELIVERED", messages["m1"]!!["status"])
        // A copy that waited for a session waited on one the restored device does not have: it goes out through the replay to failed recipients
        assertEquals(listOf("FAILED", "FAILED"), target.dump("message_recipients").filter { it["message_id"] == "s1" }.map { it["status"] })

        val attachments = target.dump("attachments").associateBy { it["id"] }
        assertNull(attachments["att-prep"])
        assertNull(attachments["att-upl-nofile"])
        assertEquals("ENCRYPTED", attachments["att-upl-file"]!!["transfer_state"])
        assertNull(attachments["att-upl-file"]!!["upload_url"])
        assertEquals(0L, attachments["att-upl-file"]!!["transferred_bytes"])
        assertEquals("REMOTE", attachments["att-dl"]!!["transfer_state"])
        assertEquals(0L, attachments["att-dl"]!!["transferred_bytes"])
        assertEquals("AVAILABLE", attachments["att-1"]!!["transfer_state"])
        assertNull(target.attachmentFiles()["33333333-3333.nyxb.part"])
    }

    @Test
    fun `should fill defaults for a column an older archive lacks and skip one it does not know`() = runTest {
        val old = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":${target.schemaVersion()}}".toByteArray())
                val conv = org.json.JSONArray().put(
                    org.json.JSONObject(
                        mapOf(
                            "id" to "c1",
                            "participants" to "[]",
                            "timestamp" to 1,
                            "type" to "DIRECT",
                            "future_column" to "x",
                        ),
                    ),
                )
                w.writeRecord(RecordType.ROWS, RowCodec.encodeRecord("conversations", conv))
                val msg = org.json.JSONArray().put(
                    org.json.JSONObject(
                        mapOf("id" to "m1", "wire_id" to "m1", "conversation_id" to "c1", "sender_id" to "s", "wire_sender_id" to "s", "content" to "c", "timestamp" to 1, "status" to "SENT", "type" to "TEXT"),
                    ),
                )
                w.writeRecord(RecordType.ROWS, RowCodec.encodeRecord("messages", msg))
                w.writeRecord(RecordType.PREFS, "{\"strings\":{\"display_name\":\"A\"}}".toByteArray())
                w.writeRecord(0x42, ByteArray(5))
                w.finish()
            }
        }

        restore(old)

        val conversation = target.dump("conversations").single()
        assertEquals("ACTIVE", conversation["status"])
        assertEquals(0L, conversation["unread_count"])
        assertEquals("an archive from before hiding imports a visible conversation", 0L, conversation["is_hidden"])
        assertEquals(0L, conversation["marked_unread"])
        assertNull(target.dump("messages").single()["reply_quote"])
    }

    @Test
    fun `should carry our own picture and the pictures of the chats that hold one`() = runTest {
        Seed.populate(source, whistle = false)
        source.put("conversation_avatars", "conversation_id" to "c-direct", "jpeg" to byteArrayOf(-1, -40, -1, -32, 9))
        source.put("account_avatar", "id" to 0, "jpeg" to byteArrayOf(-1, -40, -1, -32, 7))
        source.put("contact_pictures", "conversation_id" to "c-direct", "jpeg" to byteArrayOf(-1, -40, -1, -32, 8), "rev" to 5L)

        restore(backup())

        assertEquals(listOf("c-direct"), target.dump("conversation_avatars").map { it["conversation_id"] })
        assertEquals(listOf("blob:ffd8ffe007"), target.dump("account_avatar").map { it["jpeg"] })
        assertEquals(listOf("blob:ffd8ffe009"), target.dump("conversation_avatars").map { it["jpeg"] })
        assertEquals(listOf(listOf("c-direct", "blob:ffd8ffe008", 5L)), target.dump("contact_pictures").map { listOf(it["conversation_id"], it["jpeg"], it["rev"]) })
    }

    @Test
    fun `should carry two messages with one wire id from different senders, each with its own children`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.sameWireIdFromTwoSenders(source)

        restore(backup())

        // Both rows come back with their ids and the shared wire id
        val messages = target.dump("messages").associateBy { it["id"] }
        assertEquals("m3", messages.getValue("m3")["wire_id"])
        assertEquals("m3", messages.getValue("m6")["wire_id"])
        assertEquals(Seed.BOB, messages.getValue("m3")["sender_id"])
        assertEquals(Seed.ME, messages.getValue("m6")["sender_id"])
        // ...and each keeps its children: the attachment and its preview on Bob's, the link
        // thumbnail and the recipient row on ours
        assertEquals(listOf("m3"), target.dump("attachments").map { it["message_id"] })
        assertEquals(listOf("att-1"), target.dump("attachment_previews").map { it["attachment_id"] })
        assertEquals(setOf("m1", "m6"), target.dump("link_preview_thumbs").map { it["message_id"] }.toSet())
        assertEquals(listOf("m6"), target.dump("message_recipients").filter { it["recipient_did"] == Seed.BOB }.map { it["message_id"] })
        // ...and the key is as live as before the backup: the pair cannot be stored twice
        val dao = target.database.messageDao()
        for (sender in listOf(Seed.BOB, Seed.ME)) {
            val failure = runCatching {
                dao.insertNewMessage(MessageEntity(id = "again-$sender", wireId = "m3", conversationId = "c-direct", senderId = sender, content = "", timestamp = 1L, status = "SENT", type = "TEXT"))
            }.exceptionOrNull()
            assertTrue(failure.toString(), failure is android.database.sqlite.SQLiteConstraintException)
        }
        assertEquals("m3", dao.findBySenderAndWireId(Seed.BOB, "m3")?.id)
        assertEquals("m6", dao.findBySenderAndWireId(Seed.ME, "m3")?.id)
    }

    @Test
    fun `should carry the DID a refiled message travelled under apart from the DID it is attributed to`() = runTest {
        Seed.populate(source, whistle = false)
        source.put(
            "messages",
            "id" to "m7",
            "wire_id" to "m7",
            "conversation_id" to "c-direct",
            "sender_id" to Seed.ME,
            "wire_sender_id" to "did:peer:me-before-rejoin",
            "content" to "from before the rejoin",
            "timestamp" to 1005L,
            "status" to "SENT",
            "type" to "TEXT",
        )

        restore(backup())

        val row = target.dump("messages").single { it["id"] == "m7" }
        assertEquals(Seed.ME, row["sender_id"])
        assertEquals("did:peer:me-before-rejoin", row["wire_sender_id"])
        val dao = target.database.messageDao()
        assertEquals("m7", dao.findBySenderAndWireId("did:peer:me-before-rejoin", "m7")?.id)
        assertNull(dao.findBySenderAndWireId(Seed.ME, "m7"))
    }

    @Test
    fun `should refuse an archive from before messages had a wire id, and keep nothing`() = runTest {
        val old = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":18}".toByteArray())
                w.writeRecord(RecordType.PREFS, "{\"strings\":{\"display_name\":\"A\"}}".toByteArray())
                w.finish()
            }
        }

        assertEquals(BackupFailure.Corrupt, restoreFailure(old))

        assertNothingKept()
        assertEquals(0, target.clearAllCalls)
    }

    @Test
    fun `should clean up after a restore that died after the commit, and let the next restore succeed`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        val bytes = backup()
        // The process dies in the settings step, after the rows and keys are in, and the store is
        // unreachable so the undo itself fails: the flag stays set.
        target.navia.failRemove = true
        target.prefs.failWrite = true
        try {
            restore(bytes)
            fail()
        } catch (_: BackupException) {
        }
        assertTrue(target.marker.pending)
        assertFalse(target.setupComplete)
        assertTrue(target.navia.keys("secret").isNotEmpty())

        // The next start: the store answers again, a restore runs recovery first and then succeeds.
        target.navia.failRemove = false
        target.prefs.failWrite = false
        target.pin = "pin-record"
        restore(bytes)

        assertTrue(target.setupComplete)
        assertFalse(target.marker.pending)
        assertEquals(setOf("$ME#key-1", "$ME#key-2", "did:peer:me-g#key-1", "did:peer:invite#key-1"), target.navia.keys("secret"))
        assertEquals(2L, target.count("conversations"))
    }

    // the history the ratchet's have_until names

    private fun noteMessage(id: String, timestamp: Long, status: String) {
        source.put(
            "messages", "id" to id, "wire_id" to id, "conversation_id" to "c-note", "sender_id" to "did:peer:me-n", "wire_sender_id" to "did:peer:me-n",
            "content" to id, "timestamp" to timestamp, "status" to status, "type" to "TEXT",
        )
    }

    private fun noteConversation() = source.put(
        "conversations", "id" to "c-note", "display_name" to "Note", "participants" to BackupKit.participants("did:peer:me-n"),
        "unread_count" to 0, "is_pinned" to false, "timestamp" to 1L, "type" to "NOTE_TO_SELF", "status" to "ACTIVE",
    )

    @Test
    fun `should keep the time of the newest message the archive held, not counting a scheduled one or one still sending`() = runTest {
        noteConversation()
        noteMessage("held", 2_000L, "SENT")
        noteMessage("sending", 9_000L, "SENDING")
        noteMessage("scheduled", 99_000L, "SCHEDULED")

        restore(backup())

        assertEquals(2_000L, target.history.value)
    }

    @Test
    fun `should keep zero, not nothing, when the archive held no message`() = runTest {
        restore(backup())

        assertEquals(0L, target.history.value)
    }

    @Test
    fun `should not keep the history when the restore is undone, or when a restore that died is wiped`() = runTest {
        noteConversation()
        noteMessage("held", 2_000L, "SENT")
        val bytes = backup()
        target.failSave = true

        restoreFailure(bytes)
        assertNull(target.history.value)

        // The undo cannot reach it, as when the process dies: the next start takes it back
        target.pin = "pin-record"
        target.failSave = true
        target.history.failClear = true
        restoreFailure(bytes)
        assertEquals(2_000L, target.history.value)
        target.history.failClear = false
        target.importer().recoverInterruptedRestore()
        assertNull(target.history.value)
        assertFalse(target.marker.pending)
    }

    @Test
    fun `should wipe an interrupted restore on its own, without a new restore`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        val bytes = backup()
        target.navia.failRemove = true
        target.prefs.failWrite = true
        try {
            restore(bytes)
        } catch (_: BackupException) {
        }
        target.navia.failRemove = false

        target.importer().recoverInterruptedRestore()

        assertFalse(target.marker.pending)
        assertNothingKept()
    }

    @Test
    fun `should keep the flag set when the undo fails`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        val bytes = backup()
        target.navia.failRemove = true
        target.prefs.failWrite = true
        try {
            restore(bytes)
        } catch (_: BackupException) {
        }
        assertTrue(target.marker.pending)
        target.importer().recoverInterruptedRestore() // still failing: the flag stays
        assertTrue(target.marker.pending)
    }

    @Test
    fun `should take back the settings and the epoch it wrote when the setup flag is not written`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        val bytes = backup()
        // The settings and the epoch are written, and saving the profile, which sets the flag, fails
        target.failSave = true

        val failure = restoreFailure(bytes)

        assertTrue(failure is BackupFailure.Io)
        // The archive's phone's mediator DID and the epoch do not outlive the undo
        assertTrue("my_did_for_mediator" in target.prefs.removed)
        assertTrue("language_code" in target.prefs.removed)
        assertFalse("display_name" in target.prefs.removed)
        assertFalse("avatar" in target.prefs.removed)
        assertNothingKept()
        assertFalse(target.marker.pending)
    }

    @Test
    fun `should take back the settings and the epoch of a restore that died, at the next start`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        val bytes = backup()
        // The undo cannot reach the settings, as when the process dies: the flag stays, with the journal
        target.failSave = true
        target.prefs.failRemove = true
        target.epoch.failClear = true
        restoreFailure(bytes)
        assertTrue(target.marker.pending)
        assertNotNull(target.prefs.written)
        assertNotNull(target.epoch.value)
        target.prefs.failRemove = false
        target.epoch.failClear = false

        target.importer().recoverInterruptedRestore()

        assertFalse(target.marker.pending)
        assertNothingKept()
    }

    @Test
    fun `should keep a setting that was there before the restore, overwritten`() = runTest {
        Seed.populate(source, whistle = false)
        val bytes = backup()
        target.prefs.current = BackupPrefs(strings = mapOf("language_code" to "de"))
        target.failSave = true

        restoreFailure(bytes)

        assertFalse("language_code" in target.prefs.removed)
        assertTrue("my_did_for_mediator" in target.prefs.removed)
    }

    @Test
    fun `should keep the epoch that was there before the restore, overwritten`() = runTest {
        Seed.populate(source, whistle = false)
        val bytes = backup()
        target.epoch.value = 1_700_000_000_000L
        target.failSave = true

        restoreFailure(bytes)

        assertNotNull(target.epoch.value)
    }

    @Test
    fun `should journal a settings key the archive spells with a line break as that one key`() = runTest {
        // The key as the archive's JSON spells it (escapes), and as the settings read it (a line break and tabs)
        val keyInJson = "auto_download_rule_x\\nN\\tsecret\\tdid:peer:me#key-1"
        val key = "auto_download_rule_x\nN\tsecret\tdid:peer:me#key-1"
        val hostile = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":19,\"device_epoch\":0}".toByteArray())
                w.writeRecord(RecordType.PREFS, "{\"strings\":{\"display_name\":\"A\",\"$keyInJson\":\"v\"}}".toByteArray())
                w.finish()
            }
        }
        target.failSave = true

        restoreFailure(hostile)

        // One settings key, whole: it did not become a journal line of its own for the navia store
        assertTrue(key in target.prefs.removed)
        assertFalse(target.marker.pending)
    }

    @Test
    fun `should journal a navia key the archive spells with a line break as that one key`() = runTest {
        val key = "x\nP\tdirectory_min_version"
        val record = java.io.ByteArrayOutputStream().also { bytes ->
            java.io.DataOutputStream(bytes).apply {
                for (text in listOf("secret", key)) {
                    val encoded = text.toByteArray(Charsets.UTF_8)
                    writeShort(encoded.size)
                    write(encoded)
                }
                val value = "v".toByteArray(Charsets.UTF_8)
                writeInt(value.size)
                write(value)
            }
        }.toByteArray()
        val hostile = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":19,\"device_epoch\":0}".toByteArray())
                w.writeRecord(RecordType.NAVIA, record)
                w.writeRecord(RecordType.PREFS, "{\"strings\":{\"display_name\":\"A\"}}".toByteArray())
                w.finish()
            }
        }
        target.failSave = true

        restoreFailure(hostile)

        // The navia entry went with its whole key; the rest of it did not become a settings line
        assertTrue(target.navia.keys("secret").isEmpty())
        assertFalse("directory_min_version" in target.prefs.removed)
        assertFalse(target.marker.pending)
    }

    @Test
    fun `should take back only the settings an archive may carry when the journal names others`() = runTest {
        val staging = java.io.File(target.noBackupDir, "restore-staging").apply { mkdirs() }
        java.io.File(staging, "journal.txt").writeText("P\tpin_attempts\t\nP\tdirectory_min_version\t\nP\tlanguage_code\t\n")
        target.marker.pending = true

        target.importer().recoverInterruptedRestore()

        assertEquals(listOf("language_code"), target.prefs.removed)
        assertFalse(target.marker.pending)
    }

    @Test
    fun `should fall back to now for an absurd archived epoch`() = runTest {
        val far = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":19,\"device_epoch\":${Long.MAX_VALUE}}".toByteArray())
                w.writeRecord(RecordType.PREFS, "{\"strings\":{\"display_name\":\"A\"}}".toByteArray())
                w.finish()
            }
        }
        restore(far)
        assertEquals(target.now, target.epoch.value)
    }

    // refusals and failures: nothing is kept

    @Test
    fun `should fail a flipped byte before any row is visible`() = runTest {
        Seed.populate(source, whistle = true)
        Seed.naviaStore(source, whistle = true)
        // Media makes the archive span several segments, so the flip lands after every row record
        // was read and inserted: the rows are in the open transaction when the stream fails.
        source.file("11111111-1111.nyxb", ByteArray(3_000_000) { 1 })
        val bytes = backup()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 0x20).toByte()

        assertEquals(BackupFailure.Corrupt, restoreFailure(bytes))

        assertNothingKept()
        assertEquals(1, target.clearAllCalls)
    }

    @Test
    fun `a linked device keeps the language and the look its setup stored, and takes those it has no answer for`() = runTest {
        Seed.populate(source, whistle = false)
        suspend fun linked(held: Map<String, String>): Map<String, String> {
            val kit = BackupKit(tmp.newFolder(), prefs = FakePrefsStore(BackupPrefs(strings = held)))
            kit.importer().restoreFromLink(linkSnapshot(), BackupKit.passphrase()) {}
            return kit.prefs.written!!.strings.also { kit.close() }
        }

        val answered = linked(mapOf("language_code" to "de", "theme_mode" to "DARK", "voice_playback_speed" to "2.0"))
        val fresh = linked(emptyMap())

        assertEquals("neither is written over", setOf<String>(), answered.keys intersect setOf("language_code", "theme_mode"))
        assertEquals("1.5", answered["voice_playback_speed"])
        assertEquals(listOf("sr", "LIGHT"), listOf(fresh["language_code"], fresh["theme_mode"]))
    }

    @Test
    fun `a linked device gets no pair secret of a chat, and a restored phone gets them all`() = runTest {
        Seed.populate(source, whistle = false)
        source.raw().execSQL("UPDATE conversations SET pair_secret = 'secret-of-' || id")
        val snapshot = ByteArrayOutputStream()
        source.exporter().exportForLink(snapshot, BackupKit.passphrase()) {}
        val linked = BackupKit(tmp.newFolder("linked"))

        linked.importer().restoreFromLink(ByteArrayInputStream(snapshot.toByteArray()), BackupKit.passphrase()) {}
        restore(backup())

        fun secrets(kit: BackupKit) = kit.dump("conversations").associate { it["id"] to it["pair_secret"] }
        assertEquals(mapOf("c-direct" to null, "c-group" to null), secrets(linked))
        assertEquals(mapOf("c-direct" to "secret-of-c-direct", "c-group" to "secret-of-c-group"), secrets(target))
        linked.close()
    }

    @Test
    fun `a device linked by an older app drops the pair secrets it was given, and a main device keeps its own`() = runTest {
        Seed.populate(source, whistle = false)
        source.raw().execSQL("UPDATE conversations SET pair_secret = 'secret-of-' || id")
        val pairSecrets = LinkedPairSecrets(source.database.deviceDao(), source.database.conversationDao())

        pairSecrets.forget()
        assertEquals("secret-of-c-direct", source.dump("conversations").single { it["id"] == "c-direct" }["pair_secret"])

        source.put("own_devices", "id" to "d1", "name" to "Phone", "platform" to "android", "main" to true, "link_our_did" to "did:peer:link-us", "link_peer_did" to "did:peer:link-them")
        pairSecrets.forget()
        assertTrue(source.dump("conversations").all { it["pair_secret"] == null })
    }

    private suspend fun linkSnapshot(): ByteArrayInputStream = ByteArrayInputStream(ByteArrayOutputStream().also { source.exporter().exportForLink(it, BackupKit.passphrase()) {} }.toByteArray())

    private fun BackupKit.putLinkPair() {
        put("own_devices", "id" to "nonce", "name" to "Phone", "platform" to "", "main" to true, "link_our_did" to "did:peer:link-us", "link_peer_did" to "did:peer:link-them")
        put("mailboxes", "did" to "did:peer:link-us", "wake_key" to "key", "state" to "ACTIVE", "gen" to 3)
    }

    @Test
    fun `a mark an older restore left does not take the pair of the join that runs now`() = runTest {
        Seed.populate(source, whistle = false)
        target.putLinkPair()
        target.marker.pending = true

        target.importer().restoreFromLink(linkSnapshot(), BackupKit.passphrase()) {}

        assertEquals("did:peer:link-us", target.dump("own_devices").single()["link_our_did"])
        assertEquals(3L, target.dump("mailboxes").single()["gen"])
        assertFalse(target.marker.pending)
    }

    @Test
    fun `a link that fails after its rows committed takes them back and leaves the pair`() = runTest {
        Seed.populate(source, whistle = false)
        target.putLinkPair()
        target.failSave = true

        try {
            target.importer().restoreFromLink(linkSnapshot(), BackupKit.passphrase()) {}
            fail("the link should have failed")
        } catch (e: BackupException) {
            assertTrue(e.failure is BackupFailure.Io)
        }

        assertEquals("did:peer:link-us", target.dump("own_devices").single()["link_our_did"])
        assertEquals(1L, target.count("mailboxes"))
        assertEquals(0L, target.count("conversations") + target.count("contacts") + target.count("group_members"))
        assertFalse(target.marker.pending)
    }

    @Test
    fun `a link that fails keeps the PIN for the next try`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        val bytes = backup()

        // A link snapshot holds no navia entry, so this archive fails once the write has started
        try {
            target.importer().restoreFromLink(ByteArrayInputStream(bytes), BackupKit.passphrase()) {}
            fail("the link should have failed")
        } catch (e: BackupException) {
            assertEquals(1, target.clearAllCalls)
        }
        assertEquals("pin-record", target.pin)
    }

    @Test
    fun `should fail a flipped byte in the middle of the stream`() = runTest {
        Seed.populate(source, whistle = false)
        val bytes = backup()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x01).toByte()

        val failure = restoreFailure(bytes)

        assertTrue(failure == BackupFailure.Corrupt || failure == BackupFailure.WrongPassphrase)
        assertNothingKept()
    }

    @Test
    fun `should fail a truncated stream before any row is visible`() = runTest {
        Seed.populate(source, whistle = true)
        val bytes = backup()

        for (cut in listOf(bytes.size - 1, bytes.size - 40, bytes.size / 2, ArchiveHeader.SIZE + 10, ArchiveHeader.SIZE, 30, 0)) {
            val kit = BackupKit(tmp.newFolder("cut$cut"))
            try {
                kit.importer().restore(ByteArrayInputStream(bytes.copyOf(cut)), BackupKit.passphrase()) {}
                fail("cut at $cut should fail")
            } catch (e: BackupException) {
                assertTrue("cut $cut gave ${e.failure}", e.failure == BackupFailure.Corrupt || e.failure == BackupFailure.WrongPassphrase)
            }
            assertNothingKept(kit)
            kit.close()
        }
    }

    @Test
    fun `should fail a truncation at a segment boundary`() = runTest {
        Seed.populate(source, whistle = false)
        source.file("11111111-1111.nyxb", ByteArray(3_000_000) { 1 })
        val bytes = backup()
        val boundary = ArchiveHeader.SIZE + 2 * 1024 * 1024

        val failure = restoreFailure(bytes.copyOf(boundary))

        assertEquals(BackupFailure.Corrupt, failure)
        assertNothingKept()
    }

    @Test
    fun `should refuse a wrong passphrase and leave the PIN setup alone`() = runTest {
        Seed.populate(source, whistle = false)
        val bytes = backup()

        assertEquals(BackupFailure.WrongPassphrase, restoreFailure(bytes, BackupKit.passphrase("not it")))

        assertNothingKept()
        assertEquals(0, target.clearAllCalls)
        assertNotNull(target.pin)
    }

    @Test
    fun `should refuse an archive from a newer schema, telling the caller to update`() = runTest {
        val newer = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":${target.schemaVersion() + 1}}".toByteArray())
                w.writeRecord(RecordType.PREFS, "{\"strings\":{\"display_name\":\"A\"}}".toByteArray())
                w.finish()
            }
        }

        assertEquals(BackupFailure.NewerSchema, restoreFailure(newer))

        assertNothingKept()
        assertEquals(0, target.clearAllCalls)
    }

    @Test
    fun `should refuse an archive whose minimum reader is newer`() = runTest {
        val newer = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":2,\"app_schema\":1}".toByteArray())
                w.finish()
            }
        }
        assertEquals(BackupFailure.NewerSchema, restoreFailure(newer))
    }

    @Test
    fun `should refuse to restore into an install that is not fresh`() = runTest {
        Seed.populate(source, whistle = false)
        val bytes = backup()

        target.setupComplete = true
        assertEquals(BackupFailure.NotFreshInstall, restoreFailure(bytes))

        target.setupComplete = false
        target.put("contacts", "id" to "x", "display_name" to "x", "did" to "did:peer:x")
        assertEquals(BackupFailure.NotFreshInstall, restoreFailure(bytes))
        assertEquals(1L, target.count("contacts"))
        assertEquals(0, target.clearAllCalls)
    }

    @Test
    fun `should roll everything back when a late step fails, and never pass the setup check`() = runTest {
        Seed.populate(source, whistle = false)
        Seed.naviaStore(source, whistle = false)
        val bytes = backup()
        // The new phone already holds one of the keys: the navia import fails after the rows committed.
        target.navia.put("secret", "$BOB-pw#key-1".replace(BOB, "did:peer:bob"), "x")
        target.navia.put("secret", "did:peer:me-g#key-1", "already here")

        val failure = restoreFailure(bytes)

        assertTrue(failure is BackupFailure.Io)
        for (table in BackupKit.ALL_TABLES) assertEquals(0L, target.count(table))
        assertFalse(target.setupComplete)
        assertTrue(target.attachmentFiles().isEmpty())
        assertEquals(1, target.clearAllCalls)
        assertNull(target.epoch.value)
        assertFalse("$ME#key-1" in target.navia.keys("secret"))
    }

    @Test
    fun `should say that the disk is full and keep nothing when a restore finds no space`() = runTest {
        Seed.populate(source, whistle = false)
        source.put("contacts", "id" to "long", "display_name" to "x".repeat(100_000), "did" to "did:peer:long")
        val bytes = backup()
        // SQLite takes no page beyond the ones the empty database has
        target.database.openHelper.writableDatabase.query("PRAGMA max_page_count = 1").use { it.moveToFirst() }

        assertEquals(BackupFailure.NoSpace, restoreFailure(bytes))
        assertNothingKept()
    }

    @Test
    fun `should refuse an archive with a media name that could escape the directory`() = runTest {
        val hostile = BackupKit.bytesOf { out ->
            kotlinx.coroutines.runBlocking {
                val w = ArchiveWriter(source.crypto.encryptingStream(out, BackupKit.passphrase()))
                w.writeRecord(RecordType.MANIFEST, "{\"min_reader\":1,\"app_schema\":19}".toByteArray())
                w.writeMedia("../evil.nyxb", 3, ByteArrayInputStream(ByteArray(3)))
                w.writeRecord(RecordType.PREFS, "{\"strings\":{\"display_name\":\"A\"}}".toByteArray())
                w.finish()
            }
        }
        assertEquals(BackupFailure.Corrupt, restoreFailure(hostile))
        assertFalse(java.io.File(target.noBackupDir, "evil.nyxb").exists())
    }

    @Test
    fun `should not touch the stream's contents on a source that fails`() = runTest {
        Seed.populate(source, whistle = false)
        val bytes = backup()
        val failing = object : java.io.InputStream() {
            var served = 0
            override fun read(): Int = throw java.io.IOException("socket closed")

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served >= 2000) throw java.io.IOException("socket closed")
                val n = minOf(len, 2000 - served)
                System.arraycopy(bytes, served, b, off, n)
                served += n
                return n
            }
        }
        try {
            target.importer().restore(failing, BackupKit.passphrase()) {}
            fail()
        } catch (e: BackupException) {
            assertTrue(e.failure is BackupFailure.Io)
        }
        assertNothingKept()
    }
}
