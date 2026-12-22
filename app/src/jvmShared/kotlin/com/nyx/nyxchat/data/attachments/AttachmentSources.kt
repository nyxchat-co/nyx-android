package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import java.io.IOException
import java.io.InputStream

/**
 * What a provider says about a picked item before it is read: each member is null when the provider
 * says nothing about it.
 *
 * [toString] leaves out the name.
 */
class SourceDescription(
    val displayName: String?,
    val mediaType: String?,
    val size: Long?,
) {
    override fun toString(): String = "SourceDescription(mediaType=$mediaType, size=$size)"
}

/**
 * The source of an item can no longer be read: its grant is gone, or so is the item. It carries no
 * cause, since a provider's message can quote the URI.
 */
class SourceGoneException : IOException("Source no longer available")

/**
 * The picked items an attachment is prepared from (`docs/protocols/attachments.md`, "On the device"): `content://` URIs that a
 * picker handed the app, with a read grant.
 *
 * A grant from `ACTION_OPEN_DOCUMENT` can be kept across process deaths ([keepGrant]); one from
 * `ACTION_GET_CONTENT` lasts only as long as the activity that received it, so an item picked
 * that way must be prepared in the same process, and fails as "Source no longer available"
 * otherwise. No URI reaches a log or an exception message.
 */
interface AttachmentSources {
    /** Keeps a read grant on [uri] across process deaths where the provider offers one; false where it does not. */
    fun keepGrant(uri: String): Boolean

    /** Gives back the grant [keepGrant] kept, once the item is encrypted. Does nothing when none was kept. */
    fun releaseGrant(uri: String)

    /** Whether this app still holds a read grant on [uri], kept or for this process only. */
    fun isGranted(uri: String): Boolean

    /** What the provider says about [uri]; all null when it says nothing or cannot be asked. */
    fun describe(uri: String): SourceDescription

    /**
     * The size a picture or video of [kind] at [uri] is shown at, its orientation applied, as
     * (width, height) in pixels; null for any other kind, and where the source does not say. Only
     * the header is read, so it is cheap enough to size a bubble before the item is prepared.
     */
    fun shownSize(uri: String, kind: AttachmentKind): Pair<Int, Int>? = null

    /**
     * Opens [uri] for reading.
     *
     * @throws SourceGoneException when the grant is gone or the item no longer exists
     * @throws IOException when the provider fails otherwise
     */
    fun open(uri: String): InputStream
}
