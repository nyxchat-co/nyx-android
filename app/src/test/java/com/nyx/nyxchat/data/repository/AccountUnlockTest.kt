package com.nyx.nyxchat.data.repository

import android.app.Application
import android.content.Context
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.backup.BackupPrefKeys
import com.nyx.nyxchat.data.backup.BackupPrefs
import com.nyx.nyxchat.data.backup.UserBackupPrefsStore
import com.nyx.nyxchat.data.crypto.DatabaseEncryptionHelper
import com.nyx.nyxchat.data.crypto.SessionOpenHelperFactory
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.openWithTestKeys
import dagger.Lazy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The display name, avatar and mediator DID are rows of the encrypted database, so they are read
 * only while the data keys are open. The readers are the real repositories over real Room, built
 * as the app builds it ([DatabaseEncryptionHelper] over [SessionOpenHelperFactory]); SQLCipher's
 * native library cannot load under Robolectric, so the delegate is the framework helper.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AccountUnlockTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keyGate = KeyGate()
    private val factory = SessionOpenHelperFactory(keyGate) { FrameworkSQLiteOpenHelperFactory() }
    private val encryption = DatabaseEncryptionHelper(keyGate, factory)
    private val naviaManager: NaviaManager = mock()
    private val preferences: UserPreferences = mock()
    private val pinProtector: PinProtector = mock()
    private var database: AppDatabase? = null

    // The database is built on the first read, which a closed gate refuses, as the app's provider does
    private val accountDao = Lazy<AccountDao> { openDatabase().accountDao() }
    private val users = UserRepositoryImpl(preferences, accountDao, pinProtector)
    private val mediatorDids = MediatorDidRepositoryImpl(accountDao, naviaManager)

    // Built per call: its constructor takes the DAO, which a closed gate refuses
    private val backupSettings: suspend () -> BackupPrefs = { UserBackupPrefsStore(preferences, openDatabase().accountDao(), com.nyx.nyxchat.data.tor.routeStore(), { mock() }).read() }

    private val readers: Map<String, suspend () -> Any?> = mapOf(
        "the user" to { users.getCurrentUser() },
        "the mediator DID" to { mediatorDids.getOwnMediatorDid() },
        "the mediator DID, minted when missing" to { mediatorDids.getOrCreateOwnMediatorDid() },
        "the backup settings" to backupSettings,
    )

    @Before
    fun setUp() {
        whenever(preferences.isSetupComplete()).thenReturn(true)
    }

    @After
    fun tearDown() {
        runCatching { database?.close() }
        context.deleteDatabase(DATABASE)
    }

    private fun openDatabase(): AppDatabase = database ?: encryption.createEncryptedDatabase(context, AppDatabase::class.java, DATABASE).build()
        .also {
            encryption.attachToLock(it)
            database = it
        }

    /** What a finished setup and a first dial leave in the account row. */
    private suspend fun unlockAndStoreAccount() {
        keyGate.openWithTestKeys()
        users.saveOnboardingProfile(NAME, AVATAR, biometricsEnabled = false)
        UserBackupPrefsStore(preferences, openDatabase().accountDao(), com.nyx.nyxchat.data.tor.routeStore(), { mock() }).write(BackupPrefs(strings = mapOf(BackupPrefKeys.MEDIATOR_DID to DID)))
    }

    private suspend fun lock() {
        keyGate.close()
        factory.closeForLock()
    }

    private suspend fun assertEveryReaderRefuses() {
        for ((name, read) in readers) {
            val failure = runCatching { read() }.exceptionOrNull()
            assertTrue("$name did not refuse: $failure", failure?.isLockRefusal() == true)
        }
        assertNoDidMinted()
    }

    private suspend fun assertNoDidMinted() {
        verify(naviaManager, never()).generateDid(any(), any())
    }

    @Test
    fun `before the first PIN no reader gets a field of the account, and none mints a DID`() = runBlocking {
        assertEveryReaderRefuses()
    }

    @Test
    fun `after the lock no reader gets a field of the account, and none mints a DID`() = runBlocking {
        unlockAndStoreAccount()
        lock()

        assertEveryReaderRefuses()
    }

    @Test
    fun `after the PIN each reader gets its value, and none mints another DID`() = runBlocking {
        unlockAndStoreAccount()
        lock()
        keyGate.openWithTestKeys()

        val user = users.getCurrentUser()!!
        assertEquals(NAME, user.displayName)
        assertEquals(AVATAR, user.avatar)
        assertEquals(DID, mediatorDids.getOwnMediatorDid())
        assertEquals(DID, mediatorDids.getOrCreateOwnMediatorDid())
        // An archive carries the three under the keys they always had
        assertEquals(
            mapOf(BackupPrefKeys.DISPLAY_NAME to NAME, BackupPrefKeys.AVATAR to AVATAR, BackupPrefKeys.MEDIATOR_DID to DID, BackupPrefKeys.PRIVACY_LEVEL to "standard"),
            backupSettings().strings,
        )
        assertNoDidMinted()
    }

    @Test
    fun `undoing a restore takes back the mediator DID and leaves the profile`() = runBlocking {
        unlockAndStoreAccount()

        UserBackupPrefsStore(preferences, openDatabase().accountDao(), com.nyx.nyxchat.data.tor.routeStore(), { mock() }).remove(listOf(BackupPrefKeys.MEDIATOR_DID))

        assertNull(mediatorDids.getOwnMediatorDid())
        assertEquals(NAME, users.getCurrentUser()?.displayName)
    }

    private companion object {
        const val DATABASE = "account-unlock-test.db"
        const val NAME = "Sara"
        const val AVATAR = "avatar-1"
        const val DID = "did:peer:2.own"
    }
}
