package com.nyx.nyxchat.data.local

import androidx.sqlite.SQLiteException
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DesktopDatabaseTest {
    private lateinit var dir: File
    private lateinit var file: File
    private val gate = KeyGate()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("nyx-db").toFile()
        file = File(dir, "nyx_encrypted.db")
        gate.load(UnwrappedKeys(ByteArray(32) { (it + 1).toByte() }, ByteArray(32) { (it + 100).toByte() }))
        gate.open()
    }

    @AfterTest
    fun tearDown() {
        gate.close()
        dir.deleteRecursively()
    }

    private fun open(): AppDatabase {
        val passphrase = gate.dbPassphrase()
        return openDesktopDatabase(file, passphrase).also { passphrase.fill(0) }
    }

    @Test
    fun aWriteAfterAFailedTransactionSucceeds() = runBlocking {
        val db = open()
        try {
            val runner = DesktopTransactionRunner(db)
            val account = db.accountDao()
            account.setAvatarRev(1)
            assertFailsWith<IllegalStateException> {
                runner {
                    account.setAvatarRev(2)
                    error("abort")
                }
            }
            assertEquals(1L, account.observeAvatarRev().first())

            account.setAvatarRev(3)
            assertEquals(3L, account.observeAvatarRev().first())
        } finally {
            db.close()
        }
    }

    @Test
    fun aDamagedFileFailsItsQueriesAndIsNotDeleted() = runBlocking {
        val db = open()
        db.accountDao().setAvatarRev(1)
        db.close()
        val damaged = file.readBytes().also { it.fill(0x5a, 200, 300) }
        file.writeBytes(damaged)

        val reopened = open()
        try {
            assertFailsWith<SQLiteException> { reopened.accountDao().observeAvatarRev().first() }
        } finally {
            reopened.close()
        }
        assertContentEquals(damaged, file.readBytes())
    }

    @Test
    fun aFlowEmitsAgainAfterAWrite() = runBlocking {
        val db = open()
        try {
            val account = db.accountDao()
            val seen = Channel<Long?>(Channel.UNLIMITED)
            val collector = launch { account.observeAvatarRev().collect { seen.send(it) } }
            assertEquals(null, next(seen))
            account.setAvatarRev(3)
            assertEquals(3L, next(seen))
            account.setAvatarRev(4)
            assertEquals(4L, next(seen))
            collector.cancel()
        } finally {
            db.close()
        }
    }

    @Test
    fun theDatabaseOpensWithTheVaultKeyOnly(): Unit = runBlocking {
        open().apply {
            accountDao().setDisplayName("Ana")
            close()
        }
        open().apply {
            assertEquals("Ana", accountDao().get()?.displayName)
            close()
        }
        gate.load(UnwrappedKeys(ByteArray(32) { 9 }, ByteArray(32) { 9 }))
        val wrong = open()
        try {
            assertFailsWith<SQLiteException> { wrong.accountDao().get() }
        } finally {
            wrong.close()
        }
    }

    private suspend fun <T> next(channel: Channel<T>): T = withTimeout(5_000) { channel.receive() }
}
