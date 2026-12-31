package com.nyx.nyxchat.data.crypto

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.diag.QuietRefusals
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.ChatsUnreadableException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.auth.chatsDamage
import com.nyx.nyxchat.domain.auth.firstOrRefusal
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.security.AppLockPolicy
import com.nyx.nyxchat.domain.tor.chosenLevel
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.openWithTestKeys
import com.nyx.nyxchat.testKeys
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.AppLockObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real Room, built as the app builds it, over [SessionOpenHelper]: what Room's cached database
 * object does across the lock and the next PIN. SQLCipher's native library cannot load under
 * Robolectric, so the delegate is the framework helper; the lock logic does not depend on which.
 *
 * Room keeps one database object for every DAO, Flow and transaction, so a helper that closes the
 * database it handed out would leave Room with a dead object after the next PIN. Room's auto-close
 * object is the stable one: it asks the helper for the database on each call and tells the
 * invalidation tracker when the connection goes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class SessionOpenHelperRoomTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keyGate = KeyGate()
    private val migrations = RoomDatabase.MigrationContainer()
    private val factory = SessionOpenHelperFactory(keyGate, { database }, migrations, { context.getDatabasePath(FILE) }) { FrameworkSQLiteOpenHelperFactory() }
    private val encryption = DatabaseEncryptionHelper(keyGate, factory)
    private lateinit var database: AppDatabase
    private val collectorFailures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> collectorFailures += e })

    @Before
    fun setUp() {
        keyGate.openWithTestKeys()
        database = encryption.createEncryptedDatabase(context, AppDatabase::class.java, FILE).build()
        encryption.attachToLock(database)
    }

    @After
    fun tearDown() {
        scope.cancel()
        runCatching { database.close() }
        context.deleteDatabase(FILE)
    }

    private fun contact(id: String) = ContactEntity(id = id, displayName = "name $id", did = "did:$id")

    private suspend fun lock() {
        keyGate.close()
        factory.closeForLock()
    }

    /** Closes the database, runs [change] on its file and builds it again with [migrations]. */
    private fun reopenAfter(vararg migrations: Migration, change: (SQLiteDatabase) -> Unit) {
        database.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(FILE).path, null, SQLiteDatabase.OPEN_READWRITE).use(change)
        reopen(*migrations)
    }

    private fun reopen(vararg steps: Migration) {
        migrations.addMigrations(*steps)
        database = encryption.createEncryptedDatabase(context, AppDatabase::class.java, FILE).addMigrations(*steps).build()
        encryption.attachToLock(database)
    }

    /** Opens a session and gives AppDatabase's `@Database` version, which no run-time read of the annotation has: what Room wrote into the file it made. */
    private suspend fun openAtSchemaVersion(): Int {
        factory.openForSession()
        return database.openHelper.writableDatabase.version
    }

    @Test
    fun `a file of a newer or an unknown older build is refused at the PIN and stays as it was`() = runBlocking {
        val current = openAtSchemaVersion()
        for (version in listOf(1, current + 1)) {
            factory.openForSession()
            database.contactDao().insertContact(contact("kept-$version"))
            reopenAfter { it.version = version }

            assertThrows(ChatsUnreadableException::class.java) { runBlocking { factory.openForSession() } }

            reopenAfter {
                assertEquals(version, it.version)
                it.version = current
            }
            assertEquals("name kept-$version", database.contactDao().getContactById("kept-$version")?.displayName)
        }
    }

    @Test
    fun `an older file with a migration opens with its rows`() = runBlocking {
        val current = openAtSchemaVersion()
        database.contactDao().insertContact(contact("kept"))
        val step = object : Migration(current - 1, current) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("DROP TABLE added_before")
        }
        reopenAfter(step) {
            it.execSQL("CREATE TABLE added_before (id TEXT)")
            it.version = current - 1
        }

        factory.openForSession()

        assertEquals("name kept", database.contactDao().getContactById("kept")?.displayName)
        assertEquals(current, database.openHelper.writableDatabase.version)
    }

    @Test
    fun `a failed step or an altered schema is not a file of another version, and the file stays as it was`() = runBlocking {
        val current = openAtSchemaVersion()
        val throwing = object : Migration(current - 2, current) {
            override fun migrate(db: SupportSQLiteDatabase) = error("step")
        }
        val incomplete = object : Migration(current - 1, current) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("DROP TABLE contacts")
        }
        val alterations = listOf<(SQLiteDatabase) -> Unit>(
            { it.version = current - 2 },
            { it.version = current - 1 },
            { it.execSQL("UPDATE room_master_table SET identity_hash = 'other'") },
        )
        for (alter in alterations) {
            factory.openForSession()
            database.contactDao().insertContact(contact("kept"))
            val hash = database.openHelper.writableDatabase.query("SELECT identity_hash FROM room_master_table").use {
                it.moveToFirst()
                it.getString(0)
            }
            reopenAfter(throwing, incomplete, change = alter)

            assertThrows(IllegalStateException::class.java) { runBlocking { factory.openForSession() } }

            reopenAfter {
                it.version = current
                it.execSQL("UPDATE room_master_table SET identity_hash = '$hash'")
            }
            assertEquals("name kept", database.contactDao().getContactById("kept")?.displayName)
            database.contactDao().deleteContactById("kept")
        }
    }

    @Test
    fun `a missing or empty file is damage to a login, which leaves no new one in its place, and a new installation makes its own`() = runBlocking {
        val file = context.getDatabasePath(FILE)
        assertThrows(ChatsDamagedException::class.java) { runBlocking { factory.requireFile() } }
        assertFalse(file.exists())
        file.parentFile?.mkdirs()
        file.createNewFile()
        assertThrows(ChatsDamagedException::class.java) { runBlocking { factory.requireFile() } }
        assertEquals(0L, file.length())
        file.delete()

        factory.openForSession()
        factory.requireFile()

        assertEquals(0, database.contactDao().getContactCount())
    }

    @Test
    fun `a login of a new process finds its file before the gate opens and the database can be built`() = runBlocking {
        factory.openForSession()
        database.contactDao().insertContact(contact("kept"))
        database.close()
        keyGate.close()
        lateinit var cold: SessionOpenHelperFactory
        val built by lazy {
            DatabaseEncryptionHelper(keyGate, cold).let { it.createEncryptedDatabase(context, AppDatabase::class.java, FILE).build().also(it::attachToLock) }
        }
        cold = SessionOpenHelperFactory(keyGate, { built }, migrations, { context.getDatabasePath(FILE) }) { FrameworkSQLiteOpenHelperFactory() }

        cold.requireFile()
        keyGate.openWithTestKeys()
        cold.openForSession()

        assertEquals("name kept", built.contactDao().getContactById("kept")?.displayName)
        built.close()
    }

    @Test
    fun `a file damaged on its first page is refused at the PIN and never deleted`() = runBlocking {
        val damaged = damage(page = 0)

        assertThrows(ChatsDamagedException::class.java) { runBlocking { factory.openForSession() } }

        database.close()
        assertArrayEquals(damaged, context.getDatabasePath(FILE).readBytes())
    }

    @Test
    fun `damage a query meets is told once and reads as a refusal, and the next call has a connection that reads and writes the rest`() = runBlocking {
        database.contactDao().insertContact(contact("a"))
        database.accountDao().setAvatarRev(7)
        val page = contactsPage()
        val damaged = damage(page)
        val told = AtomicInteger()
        factory.openForSession(onDamaged = { told.incrementAndGet() })
        val account = database.accountDao()
        val revs = Channel<Long?>(Channel.UNLIMITED)
        account.observeAvatarRev().endOnLock().onEach { revs.send(it) }.launchIn(scope)
        assertEquals(7L, withTimeout(10_000) { revs.receive() })
        val onTheFirstConnection = database.openHelper.writableDatabase.query("SELECT * FROM account")

        repeat(2) {
            val failure = runCatching { database.contactDao().getContactById("a") }.exceptionOrNull()
            assertTrue("failed with $failure", failure is SQLiteDatabaseCorruptException && failure.isLockRefusal())
        }
        val first = runCatching { database.contactDao().getAllContacts().firstOrRefusal() }.exceptionOrNull()
        assertTrue("failed with $first", first?.isLockRefusal() == true)
        assertEquals(1, told.get())
        assertEquals(true, runCatching { onTheFirstConnection.moveToFirst() }.exceptionOrNull()?.chatsDamage()?.elsewhere)

        // What is not damaged: a write, the collector of before, and a transaction that keeps its connection
        account.setAvatarRev(8)
        while (withTimeout(10_000) { revs.receive() } != 8L) Unit
        database.withTransaction {
            account.setAvatarRev(9)
            runCatching { database.contactDao().getContactById("a") }
        }
        assertEquals(9L, account.observeAvatarRev().first())

        database.close()
        val bytes = context.getDatabasePath(FILE).readBytes()
        assertArrayEquals(damaged.copyOfRange(page * PAGE_BYTES, (page + 1) * PAGE_BYTES), bytes.copyOfRange(page * PAGE_BYTES, (page + 1) * PAGE_BYTES))
    }

    @Test
    fun `a damaged page locks the app at the first PIN of a process, and the second PIN stays open with the rest`() = runBlocking {
        database.contactDao().insertContact(contact("a"))
        database.accountDao().setAvatarRev(7)
        damage(contactsPage())
        keyGate.close()
        Dispatchers.setMain(Dispatchers.Unconfined)
        val disconnect: DisconnectWebSocketUseCase = mock()
        whenever(disconnect.invoke()).thenReturn(Result.Success(Unit))
        val session = AuthenticationStateManager(
            naviaInitializer = mock(),
            disconnectWebSocketUseCase = { disconnect },
            removePushRegistration = { mock() },
            requestNotificationPermission = mock(),
            clearIncomingNotifications = mock(),
            engagedCallHook = NoEngagedCallHook(),
            appLockCleanups = { emptySet() },
            attachmentTransfers = { mock() },
            keyGate = keyGate,
            databaseLock = factory,
            workHold = BackupWorkHold(),
            stayConnected = FakeStayConnectedRepository(),
            chooseInitialLevel = { chosenLevel() },
            webSocketInitializer = { mock() },
        )
        val login: NavigationHandler = mock()
        val watching = launch { AppLockObserver(session, AppLockPolicy(), login, mock(), mock(), mock()).lockWhenChatsAreDamaged() }
        try {
            session.setSetupCompletedState(true)
            suspend fun pinThenDamage() {
                keyGate.load(testKeys())
                session.onLoginSuccess()
                assertTrue(session.isAuthenticated.value)
                val failure = runCatching { database.contactDao().getContactById("a") }.exceptionOrNull()
                assertTrue("failed with $failure", failure?.isLockRefusal() == true)
            }

            pinThenDamage()
            withTimeout(10_000) { session.isAuthenticated.first { !it } }
            assertTrue(session.chatsDamaged.value)

            pinThenDamage()
            delay(300)
            assertTrue(session.isAuthenticated.value)
            verify(login, times(1)).navigateAndClearStack(any())
            database.accountDao().setAvatarRev(8)
            assertEquals(8L, database.accountDao().observeAvatarRev().first())
        } finally {
            watching.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `an open database overwrites what is deleted`() {
        val secureDelete = database.openHelper.writableDatabase.query("PRAGMA secure_delete").use {
            it.moveToFirst()
            it.getInt(0)
        }

        assertEquals(1, secureDelete)
    }

    @Test
    fun `a DAO works after the lock and the next PIN, and the same Flow collector sees a write made after it`() = runBlocking {
        val dao = database.contactDao()

        // 1. a write and a read
        dao.insertContact(contact("a"))
        assertEquals(1, dao.getContactCount())

        // 2. a Flow collector, which stays active across the lock
        val emissions = Channel<List<String>>(Channel.UNLIMITED)
        dao.getAllContacts().onEach { list -> emissions.send(list.map { it.id }) }.launchIn(scope)
        assertEquals(listOf("a"), next(emissions))

        // 3. after the lock a DAO call is the key gate's refusal, not a dead database
        lock()
        val refusal = assertThrows(Throwable::class.java) { runBlocking { dao.getContactCount() } }
        assertEquals(KeyGateClosedException::class.java, refusal.rootOf(KeyGateClosedException::class.java)?.javaClass)

        // 4. after the PIN the DAO works again, over the same Room database object
        keyGate.openWithTestKeys()
        assertEquals(1, dao.getContactCount())

        // 5. the same collector gets the next emission for a write after the reopen
        dao.insertContact(contact("b"))
        var latest = next(emissions)
        while (latest.size < 2) latest = next(emissions)
        assertEquals(listOf("a", "b"), latest)

        // 6. a transaction works too, and a second lock and PIN do the same
        database.withTransaction {
            dao.insertContact(contact("c"))
            dao.insertContact(contact("d"))
        }
        assertEquals(4, dao.getContactCount())
        // The collector has seen the write before the lock: a Flow that is told of a change after
        // the lock re-queries into the refusal and ends with it, which is the next test's case
        var settled = next(emissions)
        while (settled.size < 4) settled = next(emissions)
        lock()
        assertThrows(Throwable::class.java) { runBlocking { dao.getContactCount() } }
        keyGate.openWithTestKeys()
        dao.insertContact(contact("e"))
        assertEquals(5, dao.getContactCount())
        var again = next(emissions)
        while (again.size < 5) again = next(emissions)
        assertEquals(5, again.size)
    }

    @Test
    fun `Room's own invalidation work against the locked database never escapes as an uncaught exception`() = runBlocking {
        val uncaught = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        // As the app does at start: a refresh of Room's own may already be on its way when the lock closes the database
        QuietRefusals.install()
        try {
            val dao = database.contactDao()
            dao.insertContact(contact("a"))
            val emissions = Channel<List<String>>(Channel.UNLIMITED)
            dao.getAllContacts().onEach { emissions.send(it.map { c -> c.id }) }.launchIn(scope)
            next(emissions)

            // When - a write is followed at once by the lock, and a new collector starts while locked
            dao.insertContact(contact("b"))
            lock()
            dao.getAllContacts().onEach { }.launchIn(scope)
            kotlinx.coroutines.delay(1_000)

            // Then - nothing Room runs on its own threads reached the crash handler; the new collector,
            // which is this test's own, got the key gate's refusal
            assertEquals(emptyList<Throwable>(), uncaught.toList())
            assertTrue(collectorFailures.all { f -> f.rootOf(KeyGateClosedException::class.java) != null })
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
            // kotlinx-coroutines-test keeps what no coroutine caught, and would fail the next test of the process with it
            runCatching { runTest { } }
        }
    }

    @Test
    fun `a Flow ended on lock completes quietly when a write is followed at once by the lock`() = runBlocking {
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val collectorScope = CoroutineScope(Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> failures += e })
        try {
            val dao = database.contactDao()
            dao.insertContact(contact("a"))
            val emissions = Channel<List<String>>(Channel.UNLIMITED)
            val collector: Job = dao.getAllContacts().endOnLock().onEach { emissions.send(it.map { c -> c.id }) }.launchIn(collectorScope)
            next(emissions)

            // When - a write, then the lock at once: the collector is told of the change after it
            dao.insertContact(contact("b"))
            lock()

            // Then - the racing collector did not die: Room either re-queried before the lock, and
            // it idles until the next PIN, or after it, and the operator ended it quietly
            kotlinx.coroutines.delay(500)
            assertEquals(emptyList<Throwable>(), failures.toList())

            // and a collector that reaches the locked database ends at once, quietly
            val late = dao.getAllContacts().endOnLock().onEach { }.launchIn(collectorScope)
            withTimeout(10_000) { late.join() }
            assertTrue(late.isCompleted && !late.isCancelled)
            assertEquals(emptyList<Throwable>(), failures.toList())
        } finally {
            collectorScope.cancel()
        }
    }

    @Test
    fun `a Flow ended on lock still fails for an error that is not the lock`() = runBlocking {
        val boom = IllegalStateException("not the lock")
        val failure = runCatching { kotlinx.coroutines.flow.flow<Int> { throw boom }.endOnLock().collect { } }.exceptionOrNull()
        assertEquals(boom, failure)
    }

    @Test
    fun `a transaction refuses with the key gate's refusal while locked`() = runBlocking {
        lock()

        val refusal = assertThrows(Throwable::class.java) {
            runBlocking { database.withTransaction { database.contactDao().insertContact(contact("x")) } }
        }

        assertEquals(KeyGateClosedException::class.java, refusal.rootOf(KeyGateClosedException::class.java)?.javaClass)
    }

    @Test
    fun `a query the database closes under is the key gate's refusal while locked, and its own failure otherwise`() = runBlocking {
        fun query() = database.openHelper.writableDatabase.query("SELECT * FROM contacts")

        val underTheLock = query()
        lock()
        assertThrows(KeyGateClosedException::class.java) { underTheLock.moveToFirst() }

        keyGate.openWithTestKeys()
        val underAnOpenGate = query()
        factory.closeForLock()
        val failure = assertThrows(IllegalStateException::class.java) { underAnOpenGate.moveToFirst() }
        assertEquals(null, failure.rootOf(KeyGateClosedException::class.java))
    }

    @Test
    fun `what Room asks of a transaction as the lock closes the database is the key gate's refusal`() {
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) = Unit

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val inMemory = SupportSQLiteOpenHelper.Configuration.builder(context).callback(callback).build()
        val helper = SessionOpenHelper(inMemory, keyGate) { FrameworkSQLiteOpenHelperFactory() }
        val held = helper.writableDatabase
        assertFalse(held.inTransaction())

        keyGate.close()
        helper.closeForLock()

        assertThrows(KeyGateClosedException::class.java) { held.inTransaction() }
        assertThrows(KeyGateClosedException::class.java) { held.setTransactionSuccessful() }
    }

    /** Overwrites a part of [page] in the closed file and opens it again; returns what the file then holds. */
    private fun damage(page: Int): ByteArray {
        database.openHelper.writableDatabase
        database.close()
        val file = context.getDatabasePath(FILE)
        val damaged = file.readBytes().also { it.fill(0x5a, page * PAGE_BYTES, page * PAGE_BYTES + 100) }
        file.writeBytes(damaged)
        reopen()
        return damaged
    }

    /** The first page of the contacts table, counted from 0. */
    private fun contactsPage(): Int = database.openHelper.writableDatabase.query("SELECT rootpage FROM sqlite_master WHERE name = 'contacts'").use {
        it.moveToFirst()
        it.getInt(0) - 1
    }

    private suspend fun next(channel: Channel<List<String>>): List<String> = withTimeout(10_000) { channel.receive() }

    private fun <T : Throwable> Throwable.rootOf(type: Class<T>): Throwable? = generateSequence(this) { it.cause }.firstOrNull { type.isInstance(it) }

    private companion object {
        const val FILE = "session-helper-room-test.db"
        const val PAGE_BYTES = 4096
    }
}
