package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.crypto.VaultStorage
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import com.nyx.nyxchat.data.security.KekMac
import com.nyx.nyxchat.data.security.KekMacUnbound
import com.nyx.nyxchat.data.security.PinMacKey
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.security.DesktopDeviceTraces
import com.nyx.nyxchat.desktop.security.DesktopDeviceWipe
import com.nyx.nyxchat.desktop.security.DesktopArgon2Kdf
import com.nyx.nyxchat.desktop.security.DesktopPinMacKey
import com.nyx.nyxchat.desktop.security.DesktopVaultStorage
import com.nyx.nyxchat.desktop.security.NoBiometricKeyWrap
import com.nyx.nyxchat.desktop.security.DeviceSecretStore
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.security.DeviceTraces
import com.nyx.nyxchat.domain.security.DuressResponse
import com.nyx.nyxchat.domain.security.DuressSession
import com.nyx.nyxchat.domain.security.DuressWipe
import com.nyx.nyxchat.domain.security.VaultDestroyer
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import dagger.Binds
import dagger.Module
import dagger.Provides
import javax.inject.Singleton

@Module
interface VaultModule {
    @Binds fun pinProtector(impl: KeyVault): PinProtector

    @Binds fun vaultDestroyer(impl: KeyVault): VaultDestroyer

    @Binds fun deviceWipe(impl: DesktopDeviceWipe): DeviceWipe

    @Binds fun duressResponse(impl: DuressWipe): DuressResponse

    @Binds fun deviceTraces(impl: DesktopDeviceTraces): DeviceTraces

    @Binds fun vaultStorage(impl: DesktopVaultStorage): VaultStorage

    @Binds fun argon2Kdf(impl: DesktopArgon2Kdf): Argon2Kdf

    @Binds fun biometricKeyWrap(impl: NoBiometricKeyWrap): BiometricKeyWrap

    companion object {
        /** This graph has no session to close yet; the duress erase closes the key gate, which every reader of the keys goes through. */
        @Provides
        fun duressSession(): DuressSession = DuressSession {}

        @Provides
        fun appDirs(dirs: DesktopAppDirs): AppDirs = dirs

        @Provides
        @Singleton
        @KekMac
        fun kekMacKey(secrets: DeviceSecretStore): PinMacKey = DesktopPinMacKey(secrets)

        /** The unlocked-device binding is an Android Keystore matter; here both names are the one key. */
        @Provides
        @Singleton
        @KekMacUnbound
        fun kekMacUnboundKey(@KekMac key: PinMacKey): PinMacKey = key
    }
}
