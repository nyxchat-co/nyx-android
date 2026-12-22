package com.nyx.nyxchat.domain.call.model

import java.util.UUID

/**
 * A call's `call_id` (`docs/protocols/calls.md`, "The call protocol `navia-call/1.0`"): a lowercase UUID v4, minted by the caller and carried by
 * every message of the call.
 *
 * The natural order is the glare order of the calls protocol: the two strings compared byte by byte. Every
 * character of a valid id is lowercase hex or `-`, so comparing characters is comparing bytes.
 *
 * [toString] never shows the id: no log may carry a call id.
 */
class CallId private constructor(
    /** The id as it travels on the wire. */
    val value: String,
) : Comparable<CallId> {

    override fun compareTo(other: CallId): Int = value.compareTo(other.value)

    /** Simultaneous offers: the lower `call_id` wins, on both devices alike. */
    fun winsGlareAgainst(other: CallId): Boolean = this < other

    override fun equals(other: Any?): Boolean = other is CallId && other.value == value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = "CallId(…)"

    companion object {
        private val PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

        /** The id in [value], or null when it is not a lowercase UUID v4. */
        fun parse(value: String): CallId? = if (PATTERN.matches(value)) CallId(value) else null

        /** A fresh id. `UUID.randomUUID` is a version 4 UUID, and its string form is lowercase. */
        fun random(): CallId = CallId(UUID.randomUUID().toString())
    }
}
