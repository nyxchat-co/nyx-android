package com.nyx.nyxchat.domain.backup

import com.nyx.nyxchat.utils.logging.Logger
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

/** Opens the backup file the user picked for reading; null when it can no longer be opened. Called once per attempt: a restore closes the stream. */
fun interface BackupInput {
    fun open(): InputStream?
}

/** Opens the backup file the user chose for writing; null when it can no longer be opened. */
fun interface BackupOutput {
    fun open(): OutputStream?

    /** Deletes the file again: a backup that was cancelled or failed leaves no partial document behind. */
    fun discard() = Unit
}

/** Removes the partial document; a failure to do so is not worth more than a log line. */
fun BackupOutput.discardQuietly() {
    try {
        discard()
    } catch (e: Exception) {
        Logger.w("BackupOutput", "Partial backup not removed: ${e.javaClass.simpleName}")
    }
}

/** `nyx-backup-YYYY-MM-DD.nyxa`. */
fun backupFileName(date: LocalDate): String = "nyx-backup-$date.nyxa"
