package com.nyx.nyxchat.data.storage

import java.io.File

/** The app's folders under one test folder; the no-backup folder is the folder itself. */
class FolderAppDirs(private val folder: () -> File) : AppDirs {
    override val files: File get() = File(folder(), "files")

    override val noBackupFiles: File get() = folder()

    override val cache: File get() = File(folder(), "cache")

    override fun database(name: String): File = File(folder(), "databases/$name")
}
