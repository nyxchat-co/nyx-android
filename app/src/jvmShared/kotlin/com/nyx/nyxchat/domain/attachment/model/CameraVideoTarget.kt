package com.nyx.nyxchat.domain.attachment.model

/**
 * Where the in-app camera records one video (`docs/protocols/attachments.md`, "On the device").
 *
 * @property sourceUri what the recording is addressed by from then on: the composer's item, the
 *   item's row and the preparer all name it so
 * @property filePath the file under `noBackupFilesDir/tmp/` the camera writes, for the camera only
 *
 * [toString] leaves both out, so a target never leaks a path into a log.
 */
class CameraVideoTarget(
    val sourceUri: String,
    val filePath: String,
) {
    override fun toString(): String = "CameraVideoTarget"
}
