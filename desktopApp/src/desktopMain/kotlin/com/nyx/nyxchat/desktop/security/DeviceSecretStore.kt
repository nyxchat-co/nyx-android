package com.nyx.nyxchat.desktop.security

import com.sun.jna.Platform
import java.io.File

/** One secret that the OS keeps for this user on this computer. The caller zeroes what it reads and what it writes. */
interface DeviceSecretStore {
    /** False when the OS has nothing to hold the secret in. */
    val available: Boolean

    fun read(): ByteArray?

    fun write(secret: ByteArray)

    /** Nothing happens when there is no secret. */
    fun delete()
}

/** The stand-in where the OS has no store: it holds nothing and refuses to be written. */
object NoDeviceSecretStore : DeviceSecretStore {
    override val available: Boolean = false

    override fun read(): ByteArray? = null

    override fun write(secret: ByteArray) = throw UnsupportedOperationException("No OS secret store")

    override fun delete() = Unit
}

private const val SERVICE = "chat.nyx.vault"
private const val ACCOUNT = "kek-mac-key"

fun systemDeviceSecretStore(dirs: DesktopAppDirs): DeviceSecretStore = when {
    Platform.isMac() -> MacKeychainStore(SERVICE, ACCOUNT)
    Platform.isWindows() -> WindowsDpapiStore(File(dirs.root, "kek-mac-key.dpapi"))
    else -> SecretServiceStore(SERVICE, ACCOUNT)
}
