package com.nyx.nyxchat.domain.websocket.model

import java.util.Locale

/**
 * A frame was refused before the socket write because it is over the app's frame budget
 * (`AppConstants.WebSocket.MAX_FRAME_BYTES`, docs/protocols/attachments.md, "Limits"). Nothing of it was written, and
 * the socket stays connected, so the next frame still goes out.
 *
 * A [RuntimeException] of its own rather than an [IllegalStateException] or an
 * [IllegalArgumentException]: a caller reads an IllegalStateException from a send as a lost
 * connection (the INVITE send reports "Connection lost"), and `toAppError` reads an
 * IllegalArgumentException as invalid input. `toAppError` maps this one to "Message is too long".
 *
 * The message holds the two sizes only, as callers log the throwable and a frame names its
 * recipient and carries a message. Their digits are grouped (`786,433`) because the log sanitiser
 * redacts a bare six-digit number as a PIN.
 *
 * @property frameBytes the frame's size in UTF-8 bytes, the size OkHttp would have written
 * @property limitBytes the budget it is over
 */
class FrameTooLargeException(
    val frameBytes: Long,
    val limitBytes: Long,
) : RuntimeException("Frame of ${grouped(frameBytes)} bytes is over the ${grouped(limitBytes)}-byte budget")

private fun grouped(bytes: Long): String = String.format(Locale.ROOT, "%,d", bytes)
