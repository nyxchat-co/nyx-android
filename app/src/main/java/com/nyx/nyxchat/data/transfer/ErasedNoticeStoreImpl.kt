package com.nyx.nyxchat.data.transfer

import android.content.Context
import com.nyx.nyxchat.domain.transfer.ErasedNoticeStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject

/**
 * An empty marker file in the no-backup directory. It holds nothing about the account, and it is
 * written after the wipe, so the wipe never deletes it.
 */
class ErasedNoticeStoreImpl internal constructor(private val marker: File) : ErasedNoticeStore {
    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, MARKER))

    override fun mark() {
        marker.parentFile?.mkdirs()
        marker.createNewFile()
    }

    override fun consume(): Boolean = marker.delete()

    private companion object {
        const val MARKER = "phone_erased"
    }
}
