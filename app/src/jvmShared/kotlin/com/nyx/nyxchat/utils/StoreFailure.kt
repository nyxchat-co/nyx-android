package com.nyx.nyxchat.utils

import androidx.sqlite.SQLiteException
import com.nyx.nyxchat.domain.auth.isLockRefusal
import uniffi.navia_core.DidCommException
import java.io.IOException

/** SQLite's codes for what is wrong with the statement or the row, and not with the store: error, too big, constraint, mismatch, range. */
private val CONTENT_CODES = setOf(1, 18, 19, 20, 25)

/** SQLite's codes for a disk that does not take a write: full, and the I/O errors of a write, a sync, a directory sync and a truncate. */
private val DISK_CODES = setOf(13, 778, 1034, 1290, 1546)

private val NO_SPACE = Regex("ENOSPC|No space left|not enough space")

/** SQLite's primary code for a database another connection holds. */
private const val BUSY_CODE = 5

private val CODE = Regex("code:? ([0-9]+)")

/** What an [com.nyx.nyxchat.domain.model.AppError] keeps of a failure of navia's store: SQLite's [code], and none of navia's text. */
class NaviaStoreException(val code: Int) : Exception("Navia store failure")

/**
 * Whether the database could not read or write, over a full disk, a damaged page or a closed gate. What
 * handles an inbound frame passes such a failure on: the frame would be acknowledged with nothing stored.
 */
fun Throwable.isStoreFailure(): Boolean = isLockRefusal() || generateSequence(this) { it.cause }.any { it is SQLiteException && !it.isAboutContent() }

/** Whether the disk did not take a write, under the database or a file: it says nothing of what was to be stored, and passes. A failed read may not. */
fun Throwable.isDiskFailure(): Boolean = generateSequence(this) { it.cause }.any {
    if (it is IOException) NO_SPACE.containsMatchIn(it.message.orEmpty()) else it.sqliteCode() in DISK_CODES
}

/** Whether another connection held the database: nothing was done, and it passes. */
fun Throwable.isBusyStore(): Boolean = generateSequence(this) { it.cause }.any { it.sqliteCode()?.and(0xff) == BUSY_CODE }

private fun SQLiteException.isAboutContent(): Boolean = sqliteCode()?.let { it and 0xff } in CONTENT_CODES

/** SQLite's extended code, whose low byte is the primary one, of a failure of the app's database or navia's store; null when it names none. */
fun Throwable.sqliteCode(): Int? = when (this) {
    is NaviaStoreException -> code
    is SQLiteException, is DidCommException.DatabaseException -> CODE.find(message.orEmpty())?.let { it.groupValues[1].toInt() }
    else -> null
}
