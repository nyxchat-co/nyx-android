package com.nyx.nyxchat.data.storage

import java.io.File

/** Where the app keeps its files; each platform decides which folders these are. */
interface AppDirs {
    /** Files that stay until the app is erased. */
    val files: File

    /** Files that no backup or device transfer carries away. */
    val noBackupFiles: File

    val cache: File

    /** The file of the database called [name]; its journal files sit beside it. */
    fun database(name: String): File
}
