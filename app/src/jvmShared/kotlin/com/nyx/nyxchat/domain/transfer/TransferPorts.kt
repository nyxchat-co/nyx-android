package com.nyx.nyxchat.domain.transfer

import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream
import java.io.OutputStream

/**
 * What a paired transfer hands over: the 32-byte archive [key] and the [stream] to read or write.
 * The holder wipes [key] after use.
 */
class TransferLink<S>(val key: ByteArray, val stream: S) {
    override fun toString() = "TransferLink"
}

/** One device-to-device session, whichever side. */
interface TransferSession {
    val state: StateFlow<TransferState>

    /** Ends the session in `Failed(Cancelled)` unless it already ended. */
    fun cancel()
}

/** The old phone's side: shows the QR, confirms the SAS, writes the archive. See `TransferServer`. */
interface TransferSender : TransferSession {
    /** Starts listening and returns the QR text. Throws [TransferException] when there is no network. */
    suspend fun open(): String

    /** True when [typedDigits] match the new phone's six digits; the third wrong entry ends the session. */
    fun confirmSas(typedDigits: String): Boolean

    fun rejectSas()

    suspend fun awaitChannel(): TransferLink<OutputStream>

    /** True only for the new phone's valid completion acknowledgement within [timeoutMillis]. */
    suspend fun awaitImported(timeoutMillis: Long): Boolean
}

/** The new phone's side: dials the scanned code, shows the SAS, reads the archive. See `TransferClient`. */
interface TransferReceiver : TransferSession {
    suspend fun connect(qr: String)

    suspend fun awaitChannel(): TransferLink<InputStream>

    /** Tells the old phone the import is committed. */
    suspend fun sendImported()
}

/**
 * Makes transfer sessions. A session keeps the foreground service running from its creation until
 * it finishes, one of the link mode only once the two devices have met, and a new session replaces nothing: callers hold at most one.
 */
interface TransferSessions {
    /** [skipSas] is the link mode: the code reached the other device over a link pair and no digits are compared. */
    fun newSender(skipSas: Boolean = false): TransferSender

    /** In the link mode nobody started the dial, so it goes to an address of a network this device is on, or nowhere. */
    fun newReceiver(skipSas: Boolean = false): TransferReceiver

    /** Whether this device is on a network where a receiver of the link mode could reach another. */
    fun hasLocalNetwork(): Boolean
}

/**
 * The foreground service that keeps the process alive during a long job that is not a transfer
 * session, a backup file being written.
 */
interface TransferForeground {
    /** False when the platform refused because the app is not in the foreground. */
    fun start(sending: Boolean): Boolean

    fun stop()
}
