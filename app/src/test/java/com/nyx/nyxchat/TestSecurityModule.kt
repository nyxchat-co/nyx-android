package com.nyx.nyxchat

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.nyx.nyxchat.data.crypto.DatabaseEncryptionHelper
import com.nyx.nyxchat.data.crypto.SessionOpenHelperFactory
import com.nyx.nyxchat.data.local.preferences.SecurityPreferences
import com.nyx.nyxchat.data.security.AppIntegrityChecker
import com.nyx.nyxchat.data.security.RootDetector
import com.nyx.nyxchat.data.security.SecurityManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.security.DeviceLockState
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.mockito.Mockito
import javax.inject.Singleton

/**
 * Test module that replaces SecurityModule for unit tests.
 * Provides mock implementations that don't require Android KeyStore.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [com.nyx.nyxchat.data.security.di.SecurityModule::class],
)
object TestSecurityModule {

    @Provides
    @Singleton
    fun provideRootDetector(@ApplicationContext context: Context): RootDetector = Mockito.mock(RootDetector::class.java)

    @Provides
    @Singleton
    fun provideAppIntegrityChecker(@ApplicationContext context: Context): AppIntegrityChecker = Mockito.mock(AppIntegrityChecker::class.java)

    @Provides
    @Singleton
    fun provideSecurityPreferences(@ApplicationContext context: Context): SecurityPreferences = Mockito.mock(SecurityPreferences::class.java)

    @Provides
    @Singleton
    fun provideSecurityManager(
        @ApplicationContext context: Context,
        rootDetector: RootDetector,
        appIntegrityChecker: AppIntegrityChecker,
        securityPreferences: SecurityPreferences,
    ): SecurityManager = Mockito.mock(SecurityManager::class.java)

    @Provides
    @Singleton
    fun provideDeviceLockState(): DeviceLockState = object : DeviceLockState {
        override fun hasSecureLockScreen(): Boolean = true

        override fun isKeyguardLocked(): Boolean = false

        override fun keyguardLocked(): Flow<Boolean> = flowOf(false)
    }

    @Provides
    @Singleton
    fun provideDatabaseEncryptionHelper(): DatabaseEncryptionHelper {
        // Unencrypted in-memory databases
        return object : DatabaseEncryptionHelper(KeyGate(), SessionOpenHelperFactory(KeyGate())) {
            override fun <T : RoomDatabase> createEncryptedDatabase(
                context: Context,
                klass: Class<T>,
                databaseName: String,
            ): RoomDatabase.Builder<T> = Room.inMemoryDatabaseBuilder(context, klass)
                .allowMainThreadQueries()

            override fun getDatabasePassphrase(): ByteArray {
                return byteArrayOf() // Empty passphrase for tests
            }

            override fun clearPassphrase(passphrase: ByteArray) {
                // No-op for tests
            }
        }
    }
}
