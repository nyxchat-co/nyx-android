package com.nyx.nyxchat

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Test implementation of DatabaseEncryptionHelper that creates unencrypted in-memory databases.
 * This avoids SQLCipher KeyStore issues in unit test environments.
 */
class TestDatabaseEncryptionHelper {

    /**
     * Creates an unencrypted Room in-memory database for testing.
     * This bypasses SQLCipher completely to avoid KeyStore initialization issues.
     */
    fun <T : RoomDatabase> createEncryptedDatabase(
        context: Context,
        klass: Class<T>,
        databaseName: String,
    ): RoomDatabase.Builder<T> {
        return Room.inMemoryDatabaseBuilder(context, klass)
            .allowMainThreadQueries() // Allow synchronous database operations in tests
    }

    /**
     * Mock implementation for test compatibility
     */
    fun getDatabasePassphrase(): ByteArray {
        return byteArrayOf() // Empty passphrase for tests
    }

    /**
     * Mock implementation for test compatibility
     */
    fun clearPassphrase(passphrase: ByteArray) {
        // No-op for tests
    }
}
