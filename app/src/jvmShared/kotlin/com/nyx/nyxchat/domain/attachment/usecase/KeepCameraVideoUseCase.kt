package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.repository.CameraVideoRepository
import javax.inject.Inject

/**
 * A fresh file for the in-app camera to record a video into (`docs/protocols/attachments.md`, "On the device", "Camera
 * video"): under `noBackupFilesDir/tmp/`, never `MediaStore`. Null when none can be made.
 */
class StartCameraVideoUseCase @Inject constructor(
    private val cameraVideos: CameraVideoRepository,
) : NoParamsUseCase<CameraVideoTarget?> {

    override suspend operator fun invoke(): CameraVideoTarget? = cameraVideos.newRecording()
}

/**
 * A video the in-app camera finished recording, as the composer holds it.
 *
 * @property item the `video` item, addressed by the recording's source URI
 * @property size the raw recording's length in bytes, for the chip
 */
data class KeptCameraVideo(
    val item: OutgoingAttachment,
    val size: Long,
)

/**
 * Keeps a video the in-app camera finished recording as a `video` item the composer can send
 *; the preparer transcodes it when the message goes. Null when the
 * recording is gone or empty; nothing is kept then.
 */
class KeepCameraVideoUseCase @Inject constructor(
    private val cameraVideos: CameraVideoRepository,
) : UseCase<String, KeptCameraVideo?> {

    override suspend operator fun invoke(params: String): KeptCameraVideo? {
        val size = cameraVideos.finish(params) ?: return null
        return KeptCameraVideo(OutgoingAttachment(params, AttachmentKind.VIDEO), size)
    }
}

/**
 * Deletes a camera recording the user removed from the composer, one the camera abandoned, or one
 * the composer leaves behind unsent, so the raw video does not outlive the selection.
 */
class DiscardCameraVideoUseCase @Inject constructor(
    private val cameraVideos: CameraVideoRepository,
) {
    operator fun invoke(sourceUri: String) = cameraVideos.discard(sourceUri)
}
