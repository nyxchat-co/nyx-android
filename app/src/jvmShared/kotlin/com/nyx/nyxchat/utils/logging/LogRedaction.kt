package com.nyx.nyxchat.utils.logging

private const val REDACT_PREFIX_LENGTH = 12

/** Truncates an identifier so a DID, nonce or message id never lands in a log intact. */
internal fun redact(value: String?): String {
    if (value.isNullOrEmpty()) return "(none)"
    return if (value.length <= REDACT_PREFIX_LENGTH) "***" else "${value.take(REDACT_PREFIX_LENGTH)}…"
}
