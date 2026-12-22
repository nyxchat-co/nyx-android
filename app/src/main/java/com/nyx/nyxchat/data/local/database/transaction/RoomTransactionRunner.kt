package com.nyx.nyxchat.data.local.database.transaction

import androidx.room.withTransaction
import com.nyx.nyxchat.data.local.database.AppDatabase
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production implementation backed by Room's transaction machinery.
 */
@Singleton
class RoomTransactionRunner @Inject constructor(
    private val database: AppDatabase,
) : DatabaseTransactionRunner {
    override suspend operator fun <R> invoke(block: suspend () -> R): R = database.withTransaction { block() }
}
