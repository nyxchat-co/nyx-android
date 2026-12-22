package com.nyx.nyxchat.data.storage

import android.content.Context
import android.os.storage.StorageManager
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.storage.FreeSpaceSource
import com.nyx.nyxchat.domain.storage.StorageClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** The size of the directories and files outside the attachment store, as they are on disk. */
class StorageFootprint(
    private val databaseFiles: () -> List<File>,
    private val cacheDirectories: () -> List<File>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        databaseFiles = {
            // The encrypted database and its -wal, -shm and -journal files; other libraries keep their own databases beside it
            context.getDatabasePath(AppConstants.Database.ROOM_FILE).parentFile?.listFiles { file -> file.name.startsWith(AppConstants.Database.ROOM_FILE) }?.toList().orEmpty()
        },
        cacheDirectories = { listOfNotNull(context.cacheDir, context.externalCacheDir, context.codeCacheDir) },
    )

    fun databaseBytes(): Long = databaseFiles().sumOf { if (it.isFile) it.length() else 0L }

    fun cacheBytes(): Long = cacheDirectories().sumOf(::sizeOf)

    private fun sizeOf(file: File): Long = if (file.isFile) file.length() else file.listFiles().orEmpty().sumOf(::sizeOf)
}

/** The file system's view of the phone's main storage, which holds Nyx's private data. */
@Singleton
class DataPartitionSpace @Inject constructor(
    @ApplicationContext private val context: Context,
) : FreeSpaceSource {
    override fun totalBytes(): Long = context.filesDir.totalSpace

    /**
     * What the system would let Nyx use, which counts cache it can evict, as the Settings app does
     * (`StorageManager.getAllocatableBytes`, API 26+). Reads the file system, so off the main thread.
     */
    override fun freeBytes(): Long = try {
        val manager = context.getSystemService(StorageManager::class.java)
        manager.getAllocatableBytes(manager.getUuidForPath(context.filesDir))
    } catch (e: IOException) {
        context.filesDir.usableSpace
    } catch (e: RuntimeException) {
        context.filesDir.usableSpace
    }
}

@Singleton
class SystemStorageClock @Inject constructor() : StorageClock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
