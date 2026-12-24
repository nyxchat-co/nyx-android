package com.nyx.nyxchat.data.crypto

import android.content.Context
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import com.nyx.nyxchat.domain.auth.isLockRefusal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * [SessionOpenHelper] on a real SQLCipher file: data written in a session is read after the lock
 * and the next PIN, the file is encrypted (it does not open with another key), is keyed in raw form, and between
 * the lock and the next PIN a query refuses instead of opening the file with a kept passphrase.
 * A damaged file is refused, and SQLCipher deletes nothing of it.
 */
@RunWith(AndroidJUnit4::class)
class SessionOpenHelperDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file = File(context.cacheDir, "session-helper-test.db")
    private val keyGate = KeyGate()
    private val factory = SessionOpenHelperFactory(keyGate)

    @Before
    @After
    fun clean() {
        keyGate.close()
        runBlocking { factory.closeForLock() }
        context.deleteDatabase(file.absolutePath)
        file.delete()
    }

    @Test
    fun a_query_after_the_lock_refuses_and_the_next_pin_reads_what_was_written() {
        System.loadLibrary("sqlcipher")
        // Given - a session that writes a row
        keyGate.load(UnwrappedKeys(ByteArray(32) { 5 }, ByteArray(32) { 6 }))
        keyGate.open()
        val helper = factory.create(configuration())
        helper.writableDatabase.execSQL("CREATE TABLE t (v TEXT)")
        helper.writableDatabase.execSQL("INSERT INTO t VALUES ('kept')")

        // When - the lock
        keyGate.close()
        runBlocking { factory.closeForLock() }

        // Then - no query opens the file
        assertThrows(KeyGateClosedException::class.java) { helper.writableDatabase }

        // When - the next PIN
        keyGate.load(UnwrappedKeys(ByteArray(32) { 5 }, ByteArray(32) { 6 }))
        keyGate.open()

        // Then - the same helper reads the row
        helper.readableDatabase.query("SELECT v FROM t").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("kept", cursor.getString(0))
        }
    }

    @Test
    fun the_file_does_not_open_with_another_passphrase() {
        System.loadLibrary("sqlcipher")
        keyGate.load(UnwrappedKeys(ByteArray(32) { 5 }, ByteArray(32) { 6 }))
        keyGate.open()
        factory.create(configuration()).writableDatabase.execSQL("CREATE TABLE t (v TEXT)")
        keyGate.close()
        runBlocking { factory.closeForLock() }

        keyGate.load(UnwrappedKeys(ByteArray(32) { 9 }, ByteArray(32) { 6 }))
        keyGate.open()
        val failure = runCatching { factory.create(configuration()).writableDatabase.version }.exceptionOrNull()

        assertFalse("the file opened under another passphrase", failure == null)
    }

    @Test
    fun the_file_opens_with_the_raw_key_form_and_not_with_the_bytes_as_a_passphrase() {
        System.loadLibrary("sqlcipher")
        keyGate.load(UnwrappedKeys(ByteArray(32) { 5 }, ByteArray(32) { 6 }))
        keyGate.open()
        factory.create(configuration()).writableDatabase.execSQL("CREATE TABLE t (v TEXT)")
        keyGate.close()
        runBlocking { factory.closeForLock() }

        val spec = rawKeySpec(ByteArray(32) { 5 })
        SupportOpenHelperFactory(spec).create(configuration()).writableDatabase.use { database ->
            database.query("SELECT count(*) FROM sqlite_master WHERE name = 't'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
        val asPassphrase = runCatching {
            SupportOpenHelperFactory(ByteArray(32) { 5 }).create(configuration()).writableDatabase.version
        }.exceptionOrNull()
        assertFalse("the file opened with the raw bytes as a passphrase", asPassphrase == null)
    }

    @Test
    fun a_real_room_dao_works_through_the_lock_and_the_next_pin_on_sqlcipher() = runBlocking {
        System.loadLibrary("sqlcipher")
        val name = "session-helper-room-device-test.db"
        context.deleteDatabase(name)
        val scope = CoroutineScope(Dispatchers.IO)
        keyGate.load(UnwrappedKeys(ByteArray(32) { 5 }, ByteArray(32) { 6 }))
        keyGate.open()
        val encryption = DatabaseEncryptionHelper(keyGate, factory)
        val database = encryption.createEncryptedDatabase(context, AppDatabase::class.java, name).build()
        encryption.attachToLock(database)
        try {
            val dao = database.contactDao()
            dao.insertContact(ContactEntity("a", "A", "did:a"))
            val emissions = Channel<Int>(Channel.UNLIMITED)
            dao.getAllContacts().onEach { emissions.send(it.size) }.launchIn(scope)
            assertEquals(1, withTimeout(10_000) { emissions.receive() })

            // The lock: the DAO refuses with the key gate's refusal, not a dead database
            keyGate.close()
            runBlocking { factory.closeForLock() }
            val refusal = runCatching { dao.getContactCount() }.exceptionOrNull()
            assertTrue("refused with $refusal", generateSequence(refusal) { it.cause }.any { it is KeyGateClosedException })

            // The next PIN: the same DAO, a write, a transaction, and the same collector's next emission
            keyGate.load(UnwrappedKeys(ByteArray(32) { 5 }, ByteArray(32) { 6 }))
            keyGate.open()
            assertEquals(1, dao.getContactCount())
            database.withTransaction { dao.insertContact(ContactEntity("b", "B", "did:b")) }
            var latest = withTimeout(10_000) { emissions.receive() }
            while (latest < 2) latest = withTimeout(10_000) { emissions.receive() }
            assertEquals(2, latest)
        } finally {
            scope.cancel()
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun a_login_finds_a_missing_or_empty_file_damaged_and_a_new_database_passes_before_its_first_close() = runBlocking {
        System.loadLibrary("sqlcipher")
        val name = "session-helper-missing-test.db"
        context.deleteDatabase(name)
        keyGate.load(keys())
        keyGate.open()
        val path = context.getDatabasePath(name)
        val lock = SessionOpenHelperFactory(keyGate, { damagedDatabase }, file = { path })
        damagedDatabase = DatabaseEncryptionHelper(keyGate, lock).createEncryptedDatabase(context, AppDatabase::class.java, name).build()
        try {
            assertThrows(ChatsDamagedException::class.java) { runBlocking { lock.requireFile() } }
            path.createNewFile()
            assertThrows(ChatsDamagedException::class.java) { runBlocking { lock.requireFile() } }
            assertEquals(0L, path.length())

            path.delete()
            lock.openForSession()
            lock.requireFile()
        } finally {
            damagedDatabase.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun a_file_whose_start_or_end_is_damaged_is_refused_at_the_pin_and_never_deleted() = onADamagedFile(
        { it.also { bytes -> bytes.fill(0x5a, 0, 16) } },
        { it.also { bytes -> bytes.fill(0x5a, 200, 264) } },
        { it.copyOf(it.size / 2 / PAGE_BYTES * PAGE_BYTES) },
    ) { lock, _ ->
        assertThrows(ChatsDamagedException::class.java) { runBlocking { lock.openForSession() } }

        // As the session does with a refused start
        keyGate.close()
        lock.closeForLock()
        assertThrows(KeyGateClosedException::class.java) { damagedDatabase.openHelper.writableDatabase }
    }

    @Test
    fun a_page_damaged_under_a_session_takes_its_query_or_transaction_and_the_rest_reads_and_writes_on_at_every_pin() = onADamagedFile(
        { it.also { bytes -> bytes.fill(0x5a, contactsPage * PAGE_BYTES + 100, contactsPage * PAGE_BYTES + 164) } },
    ) { lock, database ->
        var told = 0
        var rev = 7L
        repeat(2) {
            lock.openForSession(onDamaged = { told++ })
            val revs = Channel<Long?>(Channel.UNLIMITED)
            val collector = CoroutineScope(Dispatchers.IO)
            database.accountDao().observeAvatarRev().endOnLock().onEach { revs.send(it) }.launchIn(collector)
            assertEquals(rev, withTimeout(10_000) { revs.receive() })

            val meetings: List<suspend () -> Unit> = listOf(
                { database.contactDao().getContactById("a") },
                { database.withTransaction { database.contactDao().getContactById("a") } },
            )
            for (meet in meetings) {
                val failure = runCatching { meet() }.exceptionOrNull()
                assertTrue("failed with $failure", failure?.isLockRefusal() == true)
                database.accountDao().setAvatarRev(++rev)
                while (withTimeout(10_000) { revs.receive() } != rev) Unit
            }
            assertEquals(it + 1, told)
            collector.cancel()

            keyGate.close()
            lock.closeForLock()
            keyGate.load(keys())
            keyGate.open()
        }
    }

    private lateinit var damagedDatabase: AppDatabase
    private var contactsPage = 0

    private fun keys() = UnwrappedKeys(ByteArray(32) { 5 }, ByteArray(32) { 6 })

    /** Runs [check] on the app's database after each of [damages] to its closed file, and holds the damaged pages to their bytes. */
    private fun onADamagedFile(vararg damages: (ByteArray) -> ByteArray, check: suspend (SessionOpenHelperFactory, AppDatabase) -> Unit) = runBlocking {
        System.loadLibrary("sqlcipher")
        val name = "session-helper-damage-test.db"
        for (damage in damages) {
            context.deleteDatabase(name)
            keyGate.load(keys())
            keyGate.open()
            val lock = SessionOpenHelperFactory(keyGate, { damagedDatabase })
            val encryption = DatabaseEncryptionHelper(keyGate, lock)
            fun build() = encryption.createEncryptedDatabase(context, AppDatabase::class.java, name).build().also(encryption::attachToLock)
            damagedDatabase = build()
            damagedDatabase.contactDao().insertContact(ContactEntity("a", "A", "did:a"))
            damagedDatabase.accountDao().setAvatarRev(7)
            contactsPage = damagedDatabase.openHelper.writableDatabase.query("SELECT rootpage FROM sqlite_master WHERE name = 'contacts'").use {
                it.moveToFirst()
                it.getInt(0) - 1
            }
            damagedDatabase.close()
            val path = context.getDatabasePath(name)
            val intact = path.readBytes()
            val damaged = damage(intact.copyOf())
            path.writeBytes(damaged)
            damagedDatabase = build()
            try {
                check(lock, damagedDatabase)
            } finally {
                damagedDatabase.close()
            }
            val after = path.readBytes()
            for (page in damaged.indices step PAGE_BYTES) {
                val bytes = damaged.copyOfRange(page, page + PAGE_BYTES)
                if (!bytes.contentEquals(intact.copyOfRange(page, page + PAGE_BYTES))) assertArrayEquals(bytes, after.copyOfRange(page, page + PAGE_BYTES))
            }
            assertTrue(after.size >= damaged.size)
            context.deleteDatabase(name)
        }
    }

    private fun configuration() = SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(file.absolutePath)
        .callback(
            object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            },
        )
        .build()

    private companion object {
        const val PAGE_BYTES = 4096
    }
}
