package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget

/**
 * The videos the in-app camera records (`docs/protocols/attachments.md`, "On the device"): each one is
 * written raw to a fresh file under `noBackupFilesDir/tmp/`, never to `MediaStore`, and is
 * addressed like a picked source, by a source URI string, so the composer and the send path treat
 * it as any other item. The preparer transcodes it and deletes the raw file once the item
 * is encrypted.
 *
 * The raw file is deleted when the user removes the item, at the app lock and at every start; an
 * item whose recording is gone fails as "Source no longer available".
 */
interface CameraVideoRepository {
    /**
     * A fresh file for the camera to record into, and the source URI it is kept under from then
     * on; null when none can be made. The file does not exist yet: the camera creates it.
     */
    suspend fun newRecording(): CameraVideoTarget?

    /**
     * The recording under [sourceUri] is finished: its length in bytes, or null when it is gone,
     * empty, or was never handed out by [newRecording]. A null deletes what is left of it.
     */
    suspend fun finish(sourceUri: String): Long?

    /** Deletes the recording under [sourceUri], if there is one. */
    fun discard(sourceUri: String)
}
