package com.nyx.nyxchat.data.attachments.transfer

/**
 * How an upload's target is kept in `attachments.upload_url` (`docs/protocols/attachments.md`, "On the device"), so the upload
 * resumes after a process death: `relay <handle> <token>`.
 *
 * The column is in SQLCipher, like the blob key. Its value is a capability, so it never reaches a
 * log, and it is cleared once the upload is complete.
 */
internal object UploadSession {

    private const val RELAY_PREFIX = "relay "
    private const val SEPARATOR = ' '

    fun encode(target: BlobTarget): String = when (target) {
        is BlobTarget.Relay -> RELAY_PREFIX + target.handle + SEPARATOR + target.token
    }

    /** The target [stored] names, or null for no value or one this build cannot read. */
    fun decode(stored: String?): BlobTarget? = when {
        stored == null -> null
        stored.startsWith(RELAY_PREFIX) -> {
            val parts = stored.removePrefix(RELAY_PREFIX).split(SEPARATOR)
            if (parts.size == 2 && parts.all { it.isNotEmpty() }) BlobTarget.Relay(parts[0], parts[1]) else null
        }
        else -> null
    }
}
