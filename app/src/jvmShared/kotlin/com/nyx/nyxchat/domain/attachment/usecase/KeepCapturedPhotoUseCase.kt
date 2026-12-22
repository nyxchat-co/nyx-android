package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.repository.CapturedPhotoRepository
import javax.inject.Inject

/**
 * A frame the in-app camera delivered.
 *
 * @property jpeg the frame's JPEG bytes, as the camera wrote them; the use case takes them over
 *   and they are zeroed once kept
 * @property rotationDegrees the clockwise turn that makes the frame upright
 */
class CapturedPhotoParams(
    val jpeg: ByteArray,
    val rotationDegrees: Int,
) {
    /** The bytes stay out of any log. */
    override fun toString(): String = "CapturedPhotoParams(rotationDegrees=$rotationDegrees)"
}

/**
 * Keeps a photo the in-app camera took, in memory, as an `image` item the composer can send
 * (`docs/protocols/attachments.md`, "On the device"). Null when the frame cannot be read; nothing is kept
 * then.
 */
class KeepCapturedPhotoUseCase @Inject constructor(
    private val capturedPhotos: CapturedPhotoRepository,
) : UseCase<CapturedPhotoParams, OutgoingAttachment?> {

    override suspend operator fun invoke(params: CapturedPhotoParams): OutgoingAttachment? {
        val sourceUri = capturedPhotos.keep(params.jpeg, params.rotationDegrees) ?: return null
        return OutgoingAttachment(sourceUri, AttachmentKind.IMAGE)
    }

    /** Keeps an image pasted or inserted by the keyboard in memory, as it came, and returns its source URI. */
    fun stage(bytes: ByteArray, mediaType: String?): String = capturedPhotos.stage(bytes, mediaType)
}

/**
 * Drops a kept camera photo the user removed from the composer, or one the composer leaves behind
 * unsent, so its bytes do not outlive the selection.
 */
class DiscardCapturedPhotoUseCase @Inject constructor(
    private val capturedPhotos: CapturedPhotoRepository,
) {
    operator fun invoke(sourceUri: String) = capturedPhotos.discard(sourceUri)
}
