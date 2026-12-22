package com.nyx.nyxchat.domain.attachment.repository

import android.graphics.Bitmap
import kotlinx.coroutines.flow.Flow

/**
 * What the media editor reads and writes (`docs/protocols/attachments.md`): a pending photo is decoded for
 * editing, and the edited picture takes its place under a new source URI. The edited bytes rest
 * only in memory, where a camera frame does, and the original is given back at once.
 */
interface PhotoEditRepository {
    /** Emits each time the app lock closes, which ends an edit and drops what it holds. */
    val locks: Flow<Unit>

    /**
     * The photo under [sourceUri] decoded in the isolated decoder at the editor's working size, as
     * a bitmap its caller owns; null when it cannot be read or decoded.
     */
    suspend fun open(sourceUri: String): Bitmap?

    /**
     * Keeps [edited] as a JPEG with no metadata under a new source URI and returns it; null when
     * the picture cannot be written. The original is not touched: the composer gives it back once
     * the selection still holds it and the new URI has taken its place.
     */
    suspend fun replace(edited: Bitmap): String?
}
