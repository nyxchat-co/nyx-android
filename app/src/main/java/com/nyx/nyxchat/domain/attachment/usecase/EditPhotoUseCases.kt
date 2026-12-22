package com.nyx.nyxchat.domain.attachment.usecase

import android.graphics.Bitmap
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.repository.PhotoEditRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** Decodes a pending photo for the media editor; null when it cannot be opened. */
class OpenPhotoForEditUseCase @Inject constructor(
    private val photos: PhotoEditRepository,
) : UseCase<String, Bitmap?> {
    override suspend operator fun invoke(params: String): Bitmap? = photos.open(params)
}

/** The picture the editor finished. */
class EditedPhotoParams(val edited: Bitmap) {
    /** The pixels and the URI stay out of any log. */
    override fun toString(): String = "EditedPhotoParams(${edited.width}x${edited.height})"
}

/** Keeps the edited picture under a new source URI and returns it; null when it cannot be written. */
class SaveEditedPhotoUseCase @Inject constructor(
    private val photos: PhotoEditRepository,
) : UseCase<EditedPhotoParams, String?> {
    override suspend operator fun invoke(params: EditedPhotoParams): String? = photos.replace(params.edited)
}

/** Each app lock, which closes the editor and discards its edits. */
class ObservePhotoEditLocksUseCase @Inject constructor(
    private val photos: PhotoEditRepository,
) {
    operator fun invoke(): Flow<Unit> = photos.locks
}
