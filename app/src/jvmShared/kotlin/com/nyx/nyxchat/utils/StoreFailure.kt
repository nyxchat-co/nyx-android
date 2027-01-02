package com.nyx.nyxchat.utils

import androidx.sqlite.SQLiteException
import com.nyx.nyxchat.domain.auth.isLockRefusal
import java.io.IOException

/** SQLite's codes for what is wrong with the statement or the row, and not with the store: error, too big, constraint, mismatch, range. */
private val CONTENT_CODES = setOf(1, 18, 19, 20, 25)

/** SQLite's codes for a disk that does not take a write: full, and the I/O errors of a write, a sync, a directory sync and a truncate. */
private val DISK_CODES = setOf(13, 778, 1034, 1290, 1546)

private val NO_SPACE = Regex("ENOSPC|No space left|not enough space")

/** SQLite's primary code for a database another connection holds. */
private const val BUSY_CODE = 5

private val CODE = Regex("code:? ([0-9]+)")

/**
 * Whether the database could not read or write, over a full disk, a damaged page or a closed gate. What
 * handles an inbound frame passes such a failure on: the frame would be acknowledged with nothing stored.
 */
fun Throwable.isStoreFailure(): Boolean = isLockRefusal() || generateSequence(this) { it.cause }.any { it is SQLiteException && !it.isAboutContent() }

/** Whether the disk did not take a write, under the database or a file: it says nothing of what was to be stored, and passes. A failed read may not. */
fun Throwable.isDiskFailure(): Boolean = generateSequence(this) { it.cause }.any {
    when (it) {
        is SQLiteException -> it.code() in DISK_CODES
        is IOException -> NO_SPACE.containsMatchIn(it.message.orEmpty())
        else -> false
    }
}

/** Whether another connection held the database: nothing was done, and it passes. */
fun Throwable.isBusyStore(): Boolean = generateSequence(this) { it.cause }.any { it is SQLiteException && it.code()?.and(0xff) == BUSY_CODE }

private fun SQLiteException.isAboutContent(): Boolean = code()?.let { it and 0xff } in CONTENT_CODES

/** SQLite's extended code in the message, whose low byte is the primary one, or null when it names none. */
private fun SQLiteException.code(): Int? = CODE.find(message.orEmpty())?.let { it.groupValues[1].toInt() }
