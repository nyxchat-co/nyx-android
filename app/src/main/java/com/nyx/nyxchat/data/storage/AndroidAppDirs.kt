package com.nyx.nyxchat.data.storage

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidAppDirs @Inject constructor(@ApplicationContext private val context: Context) : AppDirs {
    override val files: File get() = context.filesDir

    override val noBackupFiles: File get() = context.noBackupFilesDir

    override val cache: File get() = context.cacheDir

    override fun database(name: String): File = context.getDatabasePath(name)
}
