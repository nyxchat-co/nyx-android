package com.nyx.nyxchat.utils

import androidx.sqlite.SQLiteException
import com.nyx.nyxchat.domain.auth.isLockRefusal

/** SQLite's codes for what is wrong with the statement or the row, and not with the store: error, too big, constraint, mismatch, range. */
private val CONTENT_CODES = setOf(1, 18, 19, 20, 25)

private val CODE = Regex("code:? (\\d+)")

/**
 * Whether the database could not read or write, over a full disk, a damaged page or a closed gate. What
 * handles an inbound frame passes such a failure on: the frame would be acknowledged with nothing stored.
 */
fun Throwable.isStoreFailure(): Boolean = isLockRefusal() || generateSequence(this) { it.cause }.any { it is SQLiteException && !it.isAboutContent() }

private fun SQLiteException.isAboutContent(): Boolean = CODE.find(message.orEmpty())?.let { it.groupValues[1].toInt() and 0xff in CONTENT_CODES } == true
