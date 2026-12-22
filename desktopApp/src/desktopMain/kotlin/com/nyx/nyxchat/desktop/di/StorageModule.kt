package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.security.DeviceSecretStore
import dagger.Module
import dagger.Provides
import javax.inject.Singleton

/** Where the app keeps its files and what holds its device key: the system's when the app starts, a test's own in a test. */
@Module
class StorageModule(private val dirs: DesktopAppDirs, private val secrets: DeviceSecretStore) {
    @Provides
    @Singleton
    fun desktopAppDirs(): DesktopAppDirs = dirs

    @Provides
    @Singleton
    fun deviceSecretStore(): DeviceSecretStore = secrets
}
