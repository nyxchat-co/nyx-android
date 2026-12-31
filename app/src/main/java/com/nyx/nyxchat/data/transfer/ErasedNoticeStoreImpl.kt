package com.nyx.nyxchat.data.transfer

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** The notices of an erased phone, in the no-backup directory. */
class ErasedNoticeStoreImpl @Inject constructor(@ApplicationContext context: Context) : ErasedNoticeFiles({ context.noBackupFilesDir })
