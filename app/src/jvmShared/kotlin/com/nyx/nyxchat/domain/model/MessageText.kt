package com.nyx.nyxchat.domain.model

/**
 * The text rules the app's composers apply before a message leaves the device
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"), and the byte budget every chat text is held to so that its
 * frames fit the app's frame budget (docs/protocols/attachments.md, "Limits").
 *
 * Pure Kotlin, so the use cases and the UI state measure a draft with one definition.
 */
object MessageText {

    /**
     * The most text a whistle carries: `open` text and every basic message inside a whistle
     * thread. The organisation gateway ACKs and drops a longer one with no receipt.
     *
     * Counted in UTF-16 code units (`String.length`). The gateway counts Unicode scalar values,
     * and a string always has at least as many UTF-16 units as scalar values, so every text this
     * count accepts fits the gateway's limit too. A character outside the Basic Multilingual Plane
     * (most emoji) counts twice here.
     */
    const val MAX_WHISTLE_TEXT_LENGTH = 16_000

    private const val NUL = '\u0000'

    /**
     * [text] with every U+0000 removed and every other character kept exactly as written.
     *
     * The single definition of the rule: `WireLimits.withoutNul` in `data.navia`, which strips
     * U+0000 from every body right before it is packed, delegates here, so the composers
     * measure a draft by exactly the rule its body leaves the device under.
     *
     * Returns [text] itself when it holds no U+0000.
     */
    fun withoutNul(text: String): String = if (text.indexOf(NUL) < 0) text else text.filterNot { it == NUL }

    /**
     * What the start-a-whistle composer sends: U+0000 removed, then trimmed.
     *
     * Empty when [typed] holds only U+0000 and whitespace. The order matters: U+0000 is not
     * whitespace, so trimming first would keep the space in `"\u0000 hi"`.
     */
    fun sendable(typed: String): String = withoutNul(typed).trim()

    /**
     * Whether [typed] holds anything besides U+0000 and whitespace, the same answer as
     * `sendable(typed).isNotEmpty()` without building the string.
     */
    fun hasText(typed: String): Boolean = typed.any { it != NUL && !it.isWhitespace() }

    /**
     * UTF-16 units [content] occupies on the wire.
     *
     * A chat message is stored as typed and loses its U+0000 only when the repository packs it,
     * so the body that leaves is `withoutNul(content)`. This is that body's length, counted
     * without building it.
     */
    fun wireLength(content: String): Int = content.length - content.count { it == NUL }

    /**
     * The most a chat message's text may take on the wire: 192 KiB of the JSON string Navia writes
     * the body as ([wireBytes]). Checked before the row is stored, in every kind of conversation;
     * direct and group chats have no character limit, so this is their only one.
     *
     * It keeps every frame a chat message is packed into under the app's frame budget of 768 KiB
     * (`AppConstants.WebSocket.MAX_FRAME_BYTES`, docs/protocols/attachments.md, "Limits"), so a text the socket write
     * would refuse is refused on Send instead, with the draft kept. Between DIDs the app mints, a
     * frame is about `body × 64/27 + 12 840` bytes: the body is base64url-encoded three times
     * (signed, encrypted for the recipient, then wrapped in a forward encrypted for the mediator),
     * and the mediator's `tests/frame_budget.rs` measurements give the fixed part. At this budget
     * that is about 478 900 bytes. A text that starts with `{` or `[` and parses as JSON leaves as
     * the value Navia re-serialises, which is at most 5/4 of the text's UTF-8 size (the mediator
     * `DEPLOYMENT.md`), so about 595 400 bytes. Either way at least 191 000 bytes are left for a
     * recipient DID longer than the ones the app mints.
     *
     * A whistle text is far inside it: [MAX_WHISTLE_TEXT_LENGTH] UTF-16 units take at most 96 000
     * bytes.
     */
    const val MAX_CHAT_TEXT_BYTES = 192 * 1024

    /** The most bytes one UTF-16 unit takes in [wireBytes]: a control character's six-byte escape. */
    private const val MAX_BYTES_PER_UNIT = 6

    /**
     * Bytes [content] takes as the JSON string serde_json writes the body as, counted without
     * building it.
     *
     * - U+0000 takes nothing: the repository removes it before the body is packed ([withoutNul]).
     * - A quote, a backslash and the five control characters JSON names (backspace, tab, newline,
     *   form feed, carriage return) take two bytes.
     * - Every other character below U+0020 takes six: a backslash, `u` and four hex digits.
     * - Everything else takes its UTF-8 length: a surrogate pair four bytes, and an unpaired
     *   surrogate three, the size of the replacement character U+FFFD it can be encoded as.
     */
    fun wireBytes(content: String): Long = wireBytes(content, stopAbove = Long.MAX_VALUE)

    /**
     * Whether [content] is over [MAX_CHAT_TEXT_BYTES] by [wireBytes].
     *
     * A text short enough to fit even at six bytes a unit, at most 32 768 units, is answered from
     * its length; a longer one is measured only until it passes the budget.
     */
    fun isOverChatBudget(content: String): Boolean {
        if (content.length.toLong() * MAX_BYTES_PER_UNIT <= MAX_CHAT_TEXT_BYTES) return false
        return wireBytes(content, stopAbove = MAX_CHAT_TEXT_BYTES.toLong()) > MAX_CHAT_TEXT_BYTES
    }

    /**
     * Whether a chat text that came from the wire is longer than any composer lets one be. U+0000 counts
     * here, since a sender takes it out, and a text that is itself JSON may have grown by a quarter on
     * the way ([MAX_CHAT_TEXT_BYTES]).
     */
    fun isOverReceivedBudget(content: String): Boolean {
        val isJson = content.firstOrNull { !it.isWhitespace() }.let { it == '{' || it == '[' }
        val budget = if (isJson) MAX_CHAT_TEXT_BYTES * 5L / 4 else MAX_CHAT_TEXT_BYTES.toLong()
        return content.length > budget || wireBytes(content, stopAbove = budget) > budget
    }

    /** [wireBytes], returning as soon as the count passes [stopAbove]. */
    private fun wireBytes(content: String, stopAbove: Long): Long {
        var bytes = 0L
        var index = 0
        while (index < content.length) {
            val char = content[index]
            if (char.isHighSurrogate() && index + 1 < content.length && content[index + 1].isLowSurrogate()) {
                bytes += 4
                index += 2
            } else {
                bytes += unitBytes(char)
                index += 1
            }
            if (bytes > stopAbove) return bytes
        }
        return bytes
    }

    /** What [char] takes in serde_json's string, for anything but a surrogate pair. */
    private fun unitBytes(char: Char): Int = when (char) {
        NUL -> 0
        '"', '\\', '\b', '\t', '\n', '\u000C', '\r' -> 2
        in '\u0001'..'\u001F' -> MAX_BYTES_PER_UNIT
        in '\u0020'..'\u007F' -> 1
        in '\u0080'..'\u07FF' -> 2
        else -> 3
    }
}
