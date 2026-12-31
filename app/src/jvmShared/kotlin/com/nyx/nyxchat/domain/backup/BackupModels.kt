package com.nyx.nyxchat.domain.backup

import java.io.InputStream
import java.io.OutputStream

/**
 * Where an archive's 32-byte key comes from. The one seam both products plug into: a backup file
 * takes [Passphrase] (mode 1), a device-to-device transfer takes [Session] (mode 2).
 *
 * The holder owns the arrays and wipes them once the call returns; the archive code only reads
 * them and wipes its own copies.
 */
sealed interface BackupKeySource {
    /** The canonical recovery phrase ([RecoveryPhrase.chars]), stretched with Argon2id into the key. */
    class Passphrase(val passphrase: CharArray) : BackupKeySource

    /** A key two paired phones already agreed on; exactly [SESSION_KEY_BYTES] bytes. */
    class Session(val key: ByteArray) : BackupKeySource {
        init {
            require(key.size == SESSION_KEY_BYTES) { "A session key is $SESSION_KEY_BYTES bytes" }
        }
    }

    companion object {
        const val SESSION_KEY_BYTES = 32
    }
}

/** How far a backup or a restore has got: bytes of the archive stream moved, and records handled. */
data class BackupProgress(val bytes: Long, val records: Long)

/** What a finished backup or restore carried. */
data class BackupSummary(
    val records: Long,
    val rows: Long,
    val mediaFiles: Int,
    val bytes: Long,
    /** A backup file was written without rows of the database that could not be read. */
    val incomplete: Boolean = false,
)

/** Why a backup or a restore did not finish. */
sealed interface BackupFailure {
    /** The key did not open the archive. */
    data object WrongPassphrase : BackupFailure

    /** The archive is damaged, cut short or not an archive. Nothing was kept. */
    data object Corrupt : BackupFailure

    /** The archive comes from a newer Nyx: update Nyx first. */
    data object NewerSchema : BackupFailure

    /** This install already has an account; a restore goes onto a fresh install only. */
    data object NotFreshInstall : BackupFailure

    /** The restore ran out of space on this device. Nothing was kept. */
    data object NoSpace : BackupFailure

    /** Reading or writing the stream, the database or the files failed. */
    data class Io(val cause: Throwable? = null) : BackupFailure
}

sealed interface BackupResult<out T> {
    data class Success<T>(val value: T) : BackupResult<T>

    data class Failed(val failure: BackupFailure) : BackupResult<Nothing>
}

/**
 * The archive service the use cases call, so the domain does not know Room, Navia or Tink. The
 * transfer calls it directly with a [BackupKeySource.Session] and a socket's streams.
 *
 * Both calls close the stream they are given when they are done, as Tink's streaming AEAD needs
 * its last segment written; a caller that must keep the stream open wraps it so `close()` only
 * flushes. [create] holds one database read transaction for its whole duration, so a slow sink
 * (a socket) keeps that snapshot open; the database stays readable and writable meanwhile. [progress] is called from the thread doing the work.
 */
interface BackupArchive {
    suspend fun create(
        output: OutputStream,
        source: BackupKeySource,
        includeMedia: Boolean,
        progress: (BackupProgress) -> Unit,
    ): BackupResult<BackupSummary>

    suspend fun restore(
        input: InputStream,
        source: BackupKeySource,
        progress: (BackupProgress) -> Unit,
    ): BackupResult<BackupSummary>
}

/**
 * The archive of the snapshot that links a device (protocol 7.7), under a 32-byte key both ends derive from the link nonce. Its
 * scope is the contacts, chats, groups and device directory of the account, with no message, no attachment and no secret: the
 * export fails closed on anything else. The restore goes onto a fresh install whose PIN is set, as a backup's does, and keeps that
 * install's own mediator account and privacy level.
 */
interface LinkArchive {
    suspend fun createLink(output: OutputStream, key: ByteArray, progress: (BackupProgress) -> Unit = {}): BackupResult<BackupSummary>

    suspend fun restoreLink(input: InputStream, key: ByteArray, progress: (BackupProgress) -> Unit = {}): BackupResult<BackupSummary>

    /** The messages and files the snapshot left out, for a linked device on the same network: no secret and no setting. */
    suspend fun createHistory(output: OutputStream, key: ByteArray, progress: (BackupProgress) -> Unit = {}): BackupResult<BackupSummary>

    /**
     * Files that history into this device, which is set up already. Nothing it holds changes. [onTaken] runs once all of [input] is on
     * this device and before any of it is filed: nothing more is read from it.
     */
    suspend fun restoreHistory(input: InputStream, key: ByteArray, onTaken: () -> Unit = {}, progress: (BackupProgress) -> Unit = {}): BackupResult<BackupSummary>
}
