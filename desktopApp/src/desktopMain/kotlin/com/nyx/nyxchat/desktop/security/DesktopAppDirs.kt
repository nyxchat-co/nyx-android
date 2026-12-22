package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.storage.AppDirs
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * The directory that holds everything the app keeps on a computer: the vault, the databases and the
 * instance lock. It is private to the user (mode 0700 where the file system has modes) and outside
 * what a roaming profile or a backup would carry away.
 */
class DesktopAppDirs(val root: File) : AppDirs {
    override val files: File get() = root

    override val noBackupFiles: File get() = folder("no-backup")

    override val cache: File get() = folder("cache")

    override fun database(name: String): File = File(root, name)

    private fun folder(name: String): File = File(root, name).also { it.mkdirs() }

    /** Creates the directory when it is missing and closes it to other users. */
    fun create() {
        if (!root.isDirectory) {
            Files.createDirectories(root.toPath())
            if (isMac(osName())) excludeFromTimeMachine()
        }
        try {
            Files.setPosixFilePermissions(root.toPath(), PosixFilePermissions.fromString("rwx------"))
        } catch (e: UnsupportedOperationException) {
            // Windows: the directory under %LOCALAPPDATA% inherits the user's own access list
        }
    }

    private fun excludeFromTimeMachine() {
        try {
            ProcessBuilder("/usr/bin/tmutil", "addexclusion", root.path).redirectErrorStream(true).start().apply {
                inputStream.readBytes()
                waitFor()
            }
        } catch (e: IOException) {
            // Without tmutil the folder stays in the backup; the files in it are encrypted
        }
    }

    companion object {
        fun system(): DesktopAppDirs = resolve(osName(), System.getProperty("user.home"), System::getenv)

        fun resolve(os: String, home: String, env: (String) -> String?): DesktopAppDirs = DesktopAppDirs(
            when {
                isMac(os) -> File(home, "Library/Application Support/Nyx")
                os.startsWith("Windows") -> File(env("LOCALAPPDATA")?.takeIf { it.isNotBlank() } ?: File(home, "AppData/Local").path, "Nyx")
                else -> File(env("XDG_DATA_HOME")?.takeIf { it.startsWith("/") } ?: File(home, ".local/share").path, "nyx")
            },
        )

        private fun osName(): String = System.getProperty("os.name")

        private fun isMac(os: String): Boolean = os.startsWith("Mac")
    }
}
