package com.nyx.nyxchat.data.security.di

import android.content.Context
import com.nyx.nyxchat.data.crypto.AndroidVaultStorage
import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.crypto.SessionOpenHelperFactory
import com.nyx.nyxchat.data.crypto.VaultStorage
import com.nyx.nyxchat.data.security.AndroidBiometricKeyWrap
import com.nyx.nyxchat.data.security.AndroidKeystorePinMacKey
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import com.nyx.nyxchat.data.security.KekMac
import com.nyx.nyxchat.data.security.KekMacUnbound
import com.nyx.nyxchat.data.security.MonotonicClock
import com.nyx.nyxchat.data.security.PinMacKey
import com.nyx.nyxchat.data.security.SystemMonotonicClock
import com.nyx.nyxchat.data.security.deviceUnlocked
import com.nyx.nyxchat.domain.auth.DatabaseLock
import com.nyx.nyxchat.domain.auth.PinProtector
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Bindings of the PIN and the key vault. The [KeyVault] makes the vault for setup, through the
 * domain's [PinProtector], and is the PIN's verifier for `SecurityRepositoryImpl`. The PIN
 * vault's KEK is bound to a Keystore key, [AndroidKeystorePinMacKey], under `@KekMac`. Nothing
 * bound here touches the Keystore when it is built.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PinModule {
    @Binds
    abstract fun bindPinProtector(impl: KeyVault): PinProtector

    @Binds
    abstract fun bindVaultStorage(impl: AndroidVaultStorage): VaultStorage

    @Binds
    abstract fun bindDatabaseLock(impl: SessionOpenHelperFactory): DatabaseLock

    @Binds
    abstract fun bindBiometricKeyWrap(impl: AndroidBiometricKeyWrap): BiometricKeyWrap

    @Binds
    abstract fun bindMonotonicClock(impl: SystemMonotonicClock): MonotonicClock

    companion object {
        @Provides
        @Singleton
        @KekMac
        fun provideKekMacKey(@ApplicationContext context: Context): PinMacKey = AndroidKeystorePinMacKey(
            keyAlias = KEK_KEY_ALIAS,
            deviceUnlocked = context::deviceUnlocked,
        )

        @Provides
        @Singleton
        @KekMacUnbound
        fun provideUnboundKekMacKey(): PinMacKey = AndroidKeystorePinMacKey(keyAlias = UNBOUND_KEK_KEY_ALIAS, bindToUnlockedDevice = false)

        private const val KEK_KEY_ALIAS = "nyx_kek_mac_key"
        private const val UNBOUND_KEK_KEY_ALIAS = "nyx_kek_mac_key_unbound"
    }
}
