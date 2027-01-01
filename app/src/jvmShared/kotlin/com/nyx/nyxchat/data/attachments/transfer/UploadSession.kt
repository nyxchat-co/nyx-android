package com.nyx.nyxchat.data.attachments.transfer

/**
 * How an upload's target is kept in `attachments.upload_url` (`docs/protocols/attachments.md`, "On the device"), so the upload
 * resumes after a process death: `relay <handle> <token>`, after `mailbox ` when a mailbox was granted it.
 *
 * The column is in SQLCipher, like the blob key. A target is a capability, so it never reaches a
 * log, and it is cleared once the upload is complete: what stays then is the word `mailbox`, for an object a mailbox uploaded.
 */
internal object UploadSession {

    private const val RELAY_PREFIX = "relay "
    private const val SEPARATOR = ' '
    private const val MAILBOX = "mailbox"
    private const val MAILBOX_PREFIX = "$MAILBOX "

    fun encode(target: BlobTarget, mailbox: Boolean = false): String = when (target) {
        is BlobTarget.Relay -> (if (mailbox) MAILBOX_PREFIX else "") + RELAY_PREFIX + target.handle + SEPARATOR + target.token
    }

    /** What an item keeps once its object is complete. */
    fun complete(mailbox: Boolean): String? = MAILBOX.takeIf { mailbox }

    /** Whether the grant [stored] is of, or was, a mailbox's. */
    fun byMailbox(stored: String?): Boolean = stored == MAILBOX || stored?.startsWith(MAILBOX_PREFIX) == true

    /** The target [stored] names, or null for no value or one this build cannot read. */
    fun decode(stored: String?): BlobTarget? {
        val target = stored?.removePrefix(MAILBOX_PREFIX)?.takeIf { it.startsWith(RELAY_PREFIX) } ?: return null
        val parts = target.removePrefix(RELAY_PREFIX).split(SEPARATOR)
        return if (parts.size == 2 && parts.all { it.isNotEmpty() }) BlobTarget.Relay(parts[0], parts[1]) else null
    }
}
