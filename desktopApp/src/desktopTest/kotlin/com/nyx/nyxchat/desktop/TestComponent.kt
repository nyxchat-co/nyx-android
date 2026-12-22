package com.nyx.nyxchat.desktop

import com.nyx.nyxchat.desktop.di.DaggerDesktopComponent
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.di.StorageModule
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.security.DeviceSecretStore
import com.nyx.nyxchat.desktop.security.FakeDeviceSecretStore
import java.io.File

/** The graph over a data directory the test owns and a key store that holds nothing outside the test. */
fun testComponent(root: File, secrets: DeviceSecretStore = FakeDeviceSecretStore()): DesktopComponent =
    DaggerDesktopComponent.factory().create(StorageModule(DesktopAppDirs(root), secrets))
