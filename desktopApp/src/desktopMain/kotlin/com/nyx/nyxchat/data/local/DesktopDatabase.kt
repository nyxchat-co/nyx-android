package com.nyx.nyxchat.data.local

import androidx.room.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.AppDatabase_Impl
import com.nyx.nyxchat.data.local.database.MIGRATIONS
import com.nyx.nyxchat.data.local.driver.EncryptedSQLiteDriver
import kotlinx.coroutines.Dispatchers
import java.io.File

/** Opens the app database at [file] under [passphrase], the 32-byte key the key gate holds; the driver keeps its own copy. */
fun openDesktopDatabase(file: File, passphrase: ByteArray): AppDatabase = build(file, EncryptedSQLiteDriver(passphrase))

/**
 * The database at [file] with its key asked for at the first connection, not when the database is built: what is built before the PIN
 * holds no key, and the key gate is open by the time anything reads a row. [passphrase] hands out a copy the driver zeroes.
 */
fun openDesktopDatabase(file: File, passphrase: () -> ByteArray): AppDatabase = build(file, KeyOnFirstOpen(passphrase))

private fun build(file: File, driver: SQLiteDriver): AppDatabase = Room
    .databaseBuilder<AppDatabase>(name = file.path, factory = { AppDatabase_Impl() })
    .setDriver(driver)
    .addMigrations(*MIGRATIONS)
    .setQueryCoroutineContext(Dispatchers.IO)
    .build()

private class KeyOnFirstOpen(private val passphrase: () -> ByteArray) : SQLiteDriver, AutoCloseable {
    private val driver = lazy {
        val key = passphrase()
        try {
            EncryptedSQLiteDriver(key)
        } finally {
            key.fill(0)
        }
    }

    override val hasConnectionPool: Boolean get() = false

    override fun open(fileName: String): SQLiteConnection = driver.value.open(fileName)

    override fun close() {
        if (driver.isInitialized()) driver.value.close()
    }
}
