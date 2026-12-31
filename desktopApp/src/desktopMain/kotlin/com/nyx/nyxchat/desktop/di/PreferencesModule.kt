package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.data.local.preferences.SecurityPreferences
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.security.KekMac
import com.nyx.nyxchat.data.security.PinMacKey
import com.nyx.nyxchat.data.storage.StoragePreferences
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.storage.DesktopSettings
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import com.nyx.nyxchat.desktop.storage.OpenFiles
import com.nyx.nyxchat.desktop.storage.sealedPreferences
import com.nyx.nyxchat.domain.chat.ReactionUsageStore
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import dagger.Module
import dagger.Provides
import java.io.File
import javax.inject.Singleton

/**
 * The preference files, each sealed under its own key that the OS secret store's key yields (the same
 * [KekMac] key that binds the vault), so they open before the PIN like their Android twins. Where the
 * OS has no secret store when a file is made, that file's key rests on its name alone, as the vault does without a device key; a file bound
 * to the store fails closed, with a notice, when the store is unavailable.
 */
@Module
object PreferencesModule {
    private const val DESKTOP_LOCK_TIMEOUT_MS = 5 * 60_000L

    @Provides
    @Singleton
    fun userPreferences(dirs: DesktopAppDirs, @KekMac key: PinMacKey, open: OpenFiles, inApp: InAppNotifier): UserPreferences = UserPreferences(sealed(dirs, key, open, inApp, "user_prefs"), DESKTOP_LOCK_TIMEOUT_MS)

    @Provides
    fun reactionUsage(preferences: UserPreferences): ReactionUsageStore = preferences.reactionUsage

    @Provides
    @Singleton
    fun securityPreferences(dirs: DesktopAppDirs, @KekMac key: PinMacKey, open: OpenFiles, inApp: InAppNotifier): SecurityPreferences = SecurityPreferences(sealed(dirs, key, open, inApp, "security_prefs"))

    @Provides
    @Singleton
    fun storagePreferences(dirs: DesktopAppDirs, @KekMac key: PinMacKey, open: OpenFiles, inApp: InAppNotifier): StoragePreferences = StoragePreferences(sealed(dirs, key, open, inApp, "storage_prefs"))

    @Provides
    @Singleton
    fun desktopSettings(dirs: DesktopAppDirs, @KekMac key: PinMacKey, open: OpenFiles, inApp: InAppNotifier): DesktopSettings = DesktopSettings(sealed(dirs, key, open, inApp, "desktop_prefs"))

    @Provides
    fun updateDismissals(settings: DesktopSettings): FlexibleUpdateDismissals = settings

    private fun sealed(dirs: DesktopAppDirs, key: PinMacKey, open: OpenFiles, inApp: InAppNotifier, name: String): KeyValueStore =
        open.track(sealedPreferences(File(dirs.files, "$name.enc"), key) { inApp.error(R.string.desktop_key_store_unavailable) })
}
