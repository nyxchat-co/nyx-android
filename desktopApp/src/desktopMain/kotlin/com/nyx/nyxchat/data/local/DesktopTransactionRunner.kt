package com.nyx.nyxchat.data.local

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DesktopTransactionRunner @Inject constructor(
    private val database: AppDatabase,
) : DatabaseTransactionRunner {
    override suspend operator fun <R> invoke(block: suspend () -> R): R = database.useWriterConnection { writer -> writer.immediateTransaction { block() } }
}
