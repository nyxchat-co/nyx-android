package com.nyx.nyxchat.data.transfer

import android.content.Context
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.transfer.WipeMarker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/** [WipeMarker] as an empty file in `noBackupFilesDir`, so no backup or transfer carries it. */
class WipeMarkerImpl internal constructor(
    private val file: () -> File,
    private val ioDispatcher: CoroutineDispatcher,
) : WipeMarker {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this({ File(context.noBackupFilesDir, FILE_NAME) }, ioDispatcher)

    override suspend fun isSet(): Boolean = withContext(ioDispatcher) { file().exists() }

    override suspend fun set() {
        withContext(ioDispatcher) {
            val marker = file()
            marker.parentFile?.mkdirs()
            marker.createNewFile()
        }
    }

    override suspend fun clear() {
        withContext(ioDispatcher) { file().delete() }
    }

    internal companion object {
        const val FILE_NAME = "old_install_wiped"
    }
}
