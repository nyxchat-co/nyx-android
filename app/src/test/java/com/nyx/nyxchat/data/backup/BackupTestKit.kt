package com.nyx.nyxchat.data.backup

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.crypto.Argon2Params
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** What the store keeps for a text written through `insert`: the JSON encoding of the text, as Navia's `export_entries` returns it. */
internal fun storedForm(text: String): String = JSONObject.quote(text)

/** A Navia store held in a map, behaving like the real one for a fresh store: `importEntries` fails on an existing key. */
internal class FakeNaviaStore : BackupNaviaStore {
    val categories = ConcurrentHashMap<String, MutableMap<String, ByteArray>>()

    /** When set, `remove` throws, as a store that cannot be reached would. */
    @Volatile var failRemove = false

    fun put(category: String, key: String, value: String) {
        categories.getOrPut(category) { LinkedHashMap() }[key] = value.toByteArray(Charsets.UTF_8)
    }

    /** `put` of a record as the store's `insert` keeps it. */
    fun insert(category: String, key: String, text: String) = put(category, key, storedForm(text))

    fun keys(category: String): Set<String> = categories[category]?.keys?.toSet() ?: emptySet()

    fun text(category: String, key: String): String? = categories[category]?.get(key)?.toString(Charsets.UTF_8)

    override suspend fun exportEntries(category: String): List<NaviaEntry> = categories[category]?.map { NaviaEntry(it.key, it.value.copyOf()) } ?: emptyList()

    override suspend fun importEntries(category: String, entries: List<NaviaEntry>) {
        val target = categories.getOrPut(category) { LinkedHashMap() }
        for (entry in entries) {
            check(entry.key !in target) { "exists" }
            target[entry.key] = entry.value.copyOf()
        }
    }

    override suspend fun remove(category: String, key: String) {
        if (failRemove) throw IllegalStateException("store unavailable")
        categories[category]?.remove(key)
    }

    override suspend fun deriveBackupKey(passphrase: CharArray, salt: ByteArray, params: Argon2Params): ByteArray = MessageDigest.getInstance("SHA-256").digest(String(passphrase).toByteArray(Charsets.UTF_8) + salt)
}

internal class FakePrefsStore(var current: BackupPrefs = BackupPrefs()) : BackupPrefsStore {
    var written: BackupPrefs? = null
    var failWrite = false

    /** Runs before the settings are written, once the rows are in the database. */
    var beforeWrite: suspend () -> Unit = {}

    /** When set, [remove] throws and takes nothing back. */
    var failRemove = false

    /** The keys [remove] was asked for, in order. */
    val removed = mutableListOf<String>()

    override suspend fun read(): BackupPrefs = current

    override suspend fun write(prefs: BackupPrefs) {
        beforeWrite()
        if (failWrite) throw IllegalStateException("disk error")
        // As the store: the display name and avatar are the profile's, not written here
        written = prefs.copy(strings = prefs.strings - BackupPrefKeys.DISPLAY_NAME - BackupPrefKeys.AVATAR)
    }

    override suspend fun remove(keys: Collection<String>) {
        if (failRemove) throw IllegalStateException("disk error")
        removed += keys
        val held = written ?: return
        val left = BackupPrefs(held.strings - keys.toSet(), held.longs - keys.toSet(), held.bools - keys.toSet())
        written = if (left.strings.isEmpty() && left.longs.isEmpty() && left.bools.isEmpty()) null else left
    }
}

internal class FakeMarker(var pending: Boolean = false) : RestoreMarker {
    override fun isPending() = pending

    override fun set() {
        pending = true
    }

    override fun clear() {
        pending = false
    }
}

internal class FakeHistory(var value: Long? = null) : RestoredHistory {
    /** When set, [clear] throws and takes nothing back. */
    var failClear = false

    override fun get(): Long? = value

    override fun set(newestMs: Long) {
        value = newestMs
    }

    override fun clear() {
        if (failClear) throw IllegalStateException("disk error")
        value = null
    }
}

internal class FakeDeviceEpoch(var value: Long? = null) : DeviceEpochRepository {
    /** When set, [clear] throws and takes nothing back. */
    var failClear = false

    override fun get(): Long? = value

    override fun set(epoch: Long) {
        value = epoch
    }

    override fun clear() {
        if (failClear) throw IllegalStateException("disk error")
        value = null
    }
}

/** One phone's worth of collaborators around an in-memory Room database. */
internal class BackupKit(
    private val root: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val navia: FakeNaviaStore = FakeNaviaStore(),
    val prefs: FakePrefsStore = FakePrefsStore(),
    val epoch: FakeDeviceEpoch = FakeDeviceEpoch(),
    val marker: FakeMarker = FakeMarker(),
    val history: FakeHistory = FakeHistory(),
    var now: Long = 1_800_000_000_000L,
) {
    val database: TestAppDatabase = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val noBackupDir = File(root, "nobackup").apply { mkdirs() }
    val attachmentsDir = File(noBackupDir, "attachments").apply { mkdirs() }
    val stagingRoot = File(noBackupDir, "restore-staging")
    val fileStore = AttachmentFileStore(referencedFileNames = { emptyList() }, ioDispatcher = ioDispatcher, noBackupDir = { noBackupDir })
    val backupDatabase = RoomBackupDatabase(database)
    val crypto = BackupCrypto(navia, { false }, SecureRandom())

    var setupComplete = false
    var pin: String? = "pin-record"
    var clearAllCalls = 0
    var savedProfile: List<Any?>? = null

    /** When set, saving the profile, the step that sets the setup flag, throws before it sets it. */
    var failSave = false

    /** Runs before the profile is saved, once the settings are written. */
    var beforeSave: suspend () -> Unit = {}

    val userRepository: UserRepository = mock {
        onBlocking { isSetupComplete() } doAnswer { setupComplete }
        onBlocking { saveOnboardingProfile(any(), org.mockito.kotlin.anyOrNull(), any()) } doSuspendableAnswer {
            beforeSave()
            if (failSave) throw IllegalStateException("disk error")
            savedProfile = it.arguments.toList()
            setupComplete = true
            Unit
        }
    }
    val onboarding: OnboardingRepository = mock {
        onBlocking { getPin() } doAnswer { pin }
        onBlocking { setPin(any()) } doAnswer {
            pin = it.arguments[0] as String
            Unit
        }
        onBlocking { clearAll() } doAnswer {
            clearAllCalls++
            pin = null
            Unit
        }
    }

    fun exporter(database: BackupDatabase = backupDatabase) = BackupExporter(database, navia, DiagLogBackup, crypto, fileStore::fileFor, prefs, epoch, 123, { now }, ioDispatcher)

    fun importer(
        database: BackupDatabase = backupDatabase,
        freeBytes: (File) -> Long = { Long.MAX_VALUE },
        openStaged: (File) -> FileOutputStream = ::FileOutputStream,
    ) = BackupImporter(
        database, navia, DiagLogBackup, crypto, fileStore::fileFor, prefs, userRepository, onboarding, epoch, marker, history,
        { stagingRoot }, { now }, ioDispatcher, fileStore::hold, fileStore::release, freeBytes, openStaged,
    )

    fun close() = database.close()

    fun file(name: String, bytes: ByteArray = name.toByteArray()): File = File(attachmentsDir, name).also { it.writeBytes(bytes) }

    fun attachmentFiles(): Map<String, ByteArray> = attachmentsDir.listFiles()?.associate { it.name to it.readBytes() } ?: emptyMap()

    fun raw(): SupportSQLiteDatabase = database.openHelper.writableDatabase

    fun put(table: String, vararg values: Pair<String, Any?>) {
        val cv = ContentValues()
        for ((key, value) in values) {
            when (value) {
                null -> cv.putNull(key)
                is Boolean -> cv.put(key, if (value) 1L else 0L)
                is Int -> cv.put(key, value.toLong())
                is Long -> cv.put(key, value)
                is String -> cv.put(key, value)
                is ByteArray -> cv.put(key, value)
                else -> error("unsupported")
            }
        }
        raw().insert(table, SQLiteDatabase.CONFLICT_FAIL, cv)
    }

    /** Every row of [table], values made comparable, in a stable order. */
    fun dump(table: String): List<Map<String, Any?>> {
        val rows = ArrayList<Map<String, Any?>>()
        runBlocking {
            backupDatabase.transaction {
                query("SELECT * FROM $table") { c ->
                    while (c.next()) {
                        rows += RowCodec.readRow(c).mapValues { (_, v) -> if (v is ByteArray) "blob:" + v.joinToString("") { "%02x".format(it) } else v }
                    }
                }
            }
        }
        return rows.sortedBy { it.toString() }
    }

    fun schemaVersion(): Int = runBlocking { backupDatabase.transaction { schemaVersion() } }

    fun count(table: String): Long = runBlocking {
        backupDatabase.transaction {
            query("SELECT COUNT(*) FROM $table") {
                it.next()
                it.long(0)
            }
        }
    }

    companion object {
        val ALL_TABLES = ExportScope.TABLES.map { it.name } + ExportScope.EXCLUDED_TABLES

        fun participants(me: String, vararg others: String): String {
            val all = listOf(me to true) + others.map { it to false }
            return all.joinToString(prefix = "[", postfix = "]") { (id, self) ->
                """{"userId":"$id","displayName":"n","avatarUrl":null,"role":"MEMBER","joinedAt":1,"isCurrentUser":$self}"""
            }
        }

        const val PASSPHRASE = "correct horse battery staple"

        fun passphrase(text: String = PASSPHRASE) = com.nyx.nyxchat.domain.backup.BackupKeySource.Passphrase(text.toCharArray())

        fun bytesOf(block: (java.io.OutputStream) -> Unit): ByteArray = ByteArrayOutputStream().also { block(it) }.toByteArray()

        fun streamOf(bytes: ByteArray) = ByteArrayInputStream(bytes)
    }
}

/** What a phone holds: the state a backup is made from, and the one a restore must equal. */
internal object Seed {
    const val ME = "did:peer:me"
    const val BOB = "did:peer:bob"
    const val BOB_PAIRWISE = "did:peer:bob-pw"
    const val ORG = "did:peer:org"
    const val WHISTLE_ME = "did:peer:whistle-me"
    const val OPENER = "did:peer:opener"

    /**
     * Adds to what [populate] seeded a message of ours, `m6`, whose wire id is the one of Bob's `m3`:
     * two messages of one conversation with one wire id, from different senders. Bob's has the
     * attachment and its preview, ours a link preview thumbnail and a recipient row.
     */
    fun sameWireIdFromTwoSenders(kit: BackupKit) {
        kit.put(
            "messages",
            "id" to "m6",
            "wire_id" to "m3",
            "conversation_id" to "c-direct",
            "sender_id" to ME, "wire_sender_id" to ME,
            "content" to "ours, same wire id",
            "timestamp" to 1004L,
            "status" to "SENT",
            "type" to "TEXT",
            "link_preview" to "{\"url\":\"https://example.com\",\"has_thumb\":true}",
        )
        kit.put("link_preview_thumbs", "message_id" to "m6", "thumb" to byteArrayOf(5, 6, 7))
        kit.put("message_recipients", "message_id" to "m6", "recipient_did" to BOB, "status" to "DELIVERED", "updated_at" to 1005L)
    }

    /**
     * Seeds 1:1, group and (when [whistle]) whistle conversations with replies, link previews,
     * attachments, previews and thumbs. [inFlight] adds the rows a restore settles.
     */
    fun populate(kit: BackupKit, whistle: Boolean, inFlight: Boolean = false, files: Boolean = true) {
        kit.put("contacts", "id" to "contact-bob", "display_name" to "Bob", "did" to BOB)
        kit.put(
            "conversations", "id" to "c-direct", "display_name" to "Bob", "participants" to BackupKit.participants(ME, BOB),
            "unread_count" to 2, "is_pinned" to true, "timestamp" to 1000L, "type" to "DIRECT", "status" to "ACTIVE",
        )
        kit.put(
            "conversations", "id" to "c-group", "display_name" to "Team", "participants" to BackupKit.participants("did:peer:me-g", BOB_PAIRWISE),
            "unread_count" to 0, "is_pinned" to false, "muted_until" to Long.MAX_VALUE, "is_archived" to true, "timestamp" to 2000L, "type" to "GROUP", "status" to "ACTIVE",
        )
        kit.put(
            "messages", "id" to "m1", "wire_id" to "m1", "conversation_id" to "c-direct", "sender_id" to BOB, "wire_sender_id" to BOB, "content" to "hello é中 \"quoted\"",
            "timestamp" to 1001L, "status" to "DELIVERED", "type" to "TEXT", "attachment_references" to null, "reply_to_message_id" to null,
            "reply_quote" to null, "link_preview" to "{\"url\":\"https://example.com\",\"has_thumb\":true}",
        )
        kit.put("link_preview_thumbs", "message_id" to "m1", "thumb" to byteArrayOf(1, 2, 3, -1, 0))
        kit.put(
            "messages", "id" to "m2", "wire_id" to "m2", "conversation_id" to "c-direct", "sender_id" to ME, "wire_sender_id" to ME, "content" to "reply",
            "timestamp" to 1002L, "status" to "READ", "type" to "TEXT", "reply_to_message_id" to "m1",
            "reply_quote" to "{\"id\":\"m1\",\"from\":\"$BOB\",\"kind\":\"TEXT\",\"snippet\":\"hello\"}",
        )
        kit.put(
            "messages",
            "id" to "m3",
            "wire_id" to "m3",
            "conversation_id" to "c-direct",
            "sender_id" to BOB, "wire_sender_id" to BOB,
            "content" to "photo",
            "timestamp" to 1003L,
            "status" to "DELIVERED",
            "type" to "ATTACHMENT",
        )
        kit.put(attachment("att-1", "m3", "c-direct", 1003L, 0, "AVAILABLE", localFile = "11111111-1111.nyxb"))
        kit.put("attachment_previews", "attachment_id" to "att-1", "thumb" to byteArrayOf(9, 8, 7), "waveform" to null)
        kit.put(
            "messages",
            "id" to "g1",
            "wire_id" to "g1",
            "conversation_id" to "c-group",
            "sender_id" to ME, "wire_sender_id" to ME,
            "content" to "to the team",
            "timestamp" to 2001L,
            "status" to "SENT",
            "type" to "TEXT",
        )
        kit.put("message_recipients", "message_id" to "g1", "recipient_did" to BOB_PAIRWISE, "status" to "DELIVERED", "updated_at" to 2002L)
        kit.put(
            "group_members", "group_id" to "c-group", "group_did" to "did:peer:me-g", "display_name" to "Me", "is_self" to true,
            "added_at" to 5L, "added_by_did" to null, "left_at" to null, "left_reason" to null, "admin_did" to "did:peer:me-g",
        )
        // An invite to a group we have no conversation for yet must survive.
        kit.put(
            "incoming_group_invites", "id" to "inv-1", "group_id" to "g-pending", "inviter_group_did" to "did:peer:ig",
            "inviter_pairwise_did" to BOB_PAIRWISE, "inviter_name" to "Bob", "group_name" to null, "nonce" to "n-1",
            "received_at" to 9L, "status" to "PENDING", "admin_did" to null,
        )
        // Never carried: the inbound journal and the waiting invitations stay on the device
        kit.put(
            "inbox_journal",
            "frame_digest" to "digest-m1",
            "sender_did" to BOB_PAIRWISE,
            "message_id" to "m1",
            "payload" to null,
            "state" to "DONE",
            "attempts" to 0,
            "received_at" to 1L,
        )
        kit.put(
            "pending_invitations",
            "invite_id" to "nonce-1",
            "sender_did" to BOB_PAIRWISE,
            "sender_name" to "Bob",
            "receiver_did" to "did:peer:me-p",
            "received_at" to 1L,
        )
        if (files) kit.file("11111111-1111.nyxb", ByteArray(3000) { (it % 251).toByte() })

        if (inFlight) {
            kit.put(
                "messages",
                "id" to "s1",
                "wire_id" to "s1",
                "conversation_id" to "c-direct",
                "sender_id" to ME, "wire_sender_id" to ME,
                "content" to "stuck",
                "timestamp" to 1100L,
                "status" to "SENDING",
                "type" to "ATTACHMENT",
            )
            kit.put("message_recipients", "message_id" to "s1", "recipient_did" to BOB, "status" to "SENDING", "updated_at" to 1L)
            kit.put("message_recipients", "message_id" to "s1", "recipient_did" to "did:peer:carol-g", "status" to "AWAITING_SESSION", "updated_at" to 1L)
            kit.put(attachment("att-prep", "s1", "c-direct", 1100L, 0, "PREPARING", localFile = null))
            kit.put(attachment("att-upl-nofile", "s1", "c-direct", 1100L, 1, "UPLOADING", localFile = null, uploadUrl = "https://u/1"))
            kit.put(
                "messages",
                "id" to "s2",
                "wire_id" to "s2",
                "conversation_id" to "c-direct",
                "sender_id" to ME, "wire_sender_id" to ME,
                "content" to "mid-upload",
                "timestamp" to 1101L,
                "status" to "SENT",
                "type" to "ATTACHMENT",
            )
            kit.put(attachment("att-upl-file", "s2", "c-direct", 1101L, 0, "UPLOADING", localFile = "22222222-2222.nyxb", uploadUrl = "https://u/2", transferred = 77))
            kit.put(
                "messages",
                "id" to "d1",
                "wire_id" to "d1",
                "conversation_id" to "c-direct",
                "sender_id" to BOB, "wire_sender_id" to BOB,
                "content" to "dl",
                "timestamp" to 1102L,
                "status" to "DELIVERED",
                "type" to "ATTACHMENT",
            )
            kit.put(attachment("att-dl", "d1", "c-direct", 1102L, 0, "DOWNLOADING", localFile = "33333333-3333.nyxb", transferred = 500))
            if (files) {
                kit.file("22222222-2222.nyxb")
                kit.file("33333333-3333.nyxb.part", ByteArray(500) { 5 })
            }
        }

        if (whistle) {
            kit.put(
                "conversations", "id" to "c-whistle", "display_name" to "Org", "participants" to BackupKit.participants(WHISTLE_ME, ORG),
                "unread_count" to 0, "is_pinned" to false, "timestamp" to 3000L, "type" to "WHISTLE", "status" to "ACTIVE",
                "org_id" to "org-1", "logo_url" to "https://x/logo.png",
            )
            kit.put("whistle_features", "conversation_id" to "c-whistle", "supports_attachments" to true, "receive" to "all", "max_bytes" to 10L)
            kit.put(
                "messages", "id" to "w1", "wire_id" to "w1", "conversation_id" to "c-whistle", "sender_id" to WHISTLE_ME, "wire_sender_id" to WHISTLE_ME, "content" to "secret tip",
                "timestamp" to 3001L, "status" to "SENT", "type" to "ATTACHMENT", "link_preview" to "{}",
            )
            kit.put("link_preview_thumbs", "message_id" to "w1", "thumb" to byteArrayOf(4, 4))
            kit.put("message_recipients", "message_id" to "w1", "recipient_did" to ORG, "status" to "SENT", "updated_at" to 3002L)
            kit.put(attachment("att-w", "w1", "c-whistle", 3001L, 0, "AVAILABLE", localFile = "99999999-9999.nyxb"))
            kit.put("attachment_previews", "attachment_id" to "att-w", "thumb" to byteArrayOf(6), "waveform" to null)
            kit.put(
                "inbox_journal",
                "frame_digest" to "digest-w1",
                "sender_did" to ORG,
                "message_id" to "w1",
                "payload" to "{}",
                "state" to "PENDING",
                "attempts" to 1,
                "received_at" to 2L,
            )
            kit.put("contacts", "id" to "contact-org", "display_name" to "Org", "did" to ORG)
            if (files) kit.file("99999999-9999.nyxb", ByteArray(100) { 7 })
        }
    }

    fun naviaStore(kit: BackupKit, whistle: Boolean) {
        val store = kit.navia
        store.put("secret", "$ME#key-1", "me-signing")
        store.put("secret", "$ME#key-2", "me-encrypt")
        store.put("secret", "did:peer:me-g#key-1", "group-key")
        store.put("secret", "did:peer:invite#key-1", "invite-key")
        store.put("secret", "did:peer:orphan#key-1", "no row names this one")
        store.insert("pending_connections", "nonce-1", "{\"did\":\"did:peer:invite\"}")
        store.insert("pending_connections", "__pending_index", "{\"entries\":[]}")
        store.put("messages", "m1", "packed message copy (not carried)")
        if (whistle) {
            store.put("secret", "$WHISTLE_ME#key-1", "whistle-signing")
            store.put("secret", "$WHISTLE_ME#key-2", "whistle-encrypt")
            store.put("secret", "$ORG#key-1", "org-key")
            store.put("secret", "$OPENER#key-1", "opener-signing")
            store.put("secret", "not-a-did-key", "unclassifiable")
            store.insert("whistle_accounts", NaviaManager.whistleAccountKey(WHISTLE_ME), "{\"did\":\"$WHISTLE_ME\",\"established\":true}")
            store.insert("pending_whistles", "nonce-w", "{\"whistle_did\":\"$OPENER\",\"opener_did\":\"$ORG\",\"nonce\":\"nonce-w\",\"org_id\":\"org-1\"}")
            store.insert("pending_whistles", "__pending_index", "{\"entries\":[{\"nonce\":\"nonce-w\",\"created_at\":1}]}")
        }
    }

    fun attachment(
        id: String,
        messageId: String,
        conversationId: String,
        messageTimestamp: Long,
        index: Int,
        state: String,
        localFile: String?,
        uploadUrl: String? = null,
        transferred: Long = 0,
        blobId: String? = "blob-$id",
    ): Pair<String, Array<Pair<String, Any?>>> = "attachments" to arrayOf(
        "id" to id, "message_id" to messageId, "conversation_id" to conversationId, "message_timestamp" to messageTimestamp, "item_index" to index, "kind" to "IMAGE", "media_type" to "image/jpeg", "sniffed_type" to null,
        "filename" to null, "size" to 3000L, "padded_size" to 4096L, "width" to 10, "height" to 20, "duration_ms" to null,
        "blob_id" to blobId, "blob_key" to ByteArray(32) { it.toByte() }, "digest" to ByteArray(32) { 1 }, "local_file" to localFile,
        "source_uri" to null, "transfer_state" to state, "transferred_bytes" to transferred, "upload_url" to uploadUrl,
        "uploaded_at" to null, "peer_fetch_state" to null, "peer_delete_state" to null,
    )

    private fun BackupKit.put(row: Pair<String, Array<Pair<String, Any?>>>) = put(row.first, *row.second)
}
