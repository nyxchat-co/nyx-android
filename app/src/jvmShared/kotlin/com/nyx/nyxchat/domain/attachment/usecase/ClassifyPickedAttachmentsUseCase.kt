package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.FeaturesLimits
import com.nyx.nyxchat.domain.attachment.MediaLimits
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.PickedSource
import com.nyx.nyxchat.domain.attachment.model.PickedSourceKind
import com.nyx.nyxchat.domain.attachment.repository.PickedSourceRepository
import javax.inject.Inject

/**
 * What the attach sheet handed over.
 *
 * @property uris the picked `content://` URIs, as text, in the order picked
 * @property fromPhotoPicker true for the Photo Picker, whose picks are photos or videos, a photo
 *   whose bytes say it is animated going as a file; false for the document picker, whose picks
 *   are files whatever they hold
 */
data class ClassifyPickedAttachmentsParams(
    val uris: List<String>,
    val fromPhotoPicker: Boolean,
)

/**
 * One pick the sheet decided on.
 *
 * @property item what is sent: its kind, and [OutgoingAttachment.sentAsFile] when the decision was
 *   a `file` for a picture
 * @property displayName the provider's name for the pick, for the composer's chip only; the row
 *   reads and sanitises the name itself when it is written, and this one is never stored or logged
 * @property size the pick's length in bytes, when the provider says
 * @property animated whether the pick is an animated image sent as an `image`: the media editor
 *   would re-encode its first frame, so it is not editable
 */
data class ClassifiedPick(
    val item: OutgoingAttachment,
    val displayName: String?,
    val size: Long?,
    val animated: Boolean = false,
) {
    /** The name stays out, so a pick never leaks it into a log. */
    override fun toString(): String = "ClassifiedPick(item=$item, size=$size)"
}

/**
 * The sheet's decision for each pick.
 *
 * @property items the items to send, in the order picked, each with its kind
 * @property tooLarge the picks whose provider says they are over the largest size any attachment
 *   has, Photo Picker videos aside; no item is made for them, and the composer says so
 * @property tooLong the Photo Picker videos whose probe reads them longer than
 *   [MediaLimits.MAX_VIDEO_DURATION_MS]; no item is made for them, and the composer says so
 */
data class ClassifiedPicks(
    val items: List<ClassifiedPick>,
    val tooLarge: List<String>,
    val tooLong: List<String> = emptyList(),
)

/**
 * Decides, before any row exists, what each picked source is sent as (`docs/protocols/attachments.md`, "On the device"). From
 * the Photo Picker, an animated GIF, WebP or PNG over [AnimatedImageTypes.MAX_BYTES] goes as a
 * `file`, as picked, marked [OutgoingAttachment.sentAsFile]; every other pick is an `image` item,
 * which the preparer re-encodes (a still) or sanitizes (an animation under the cap), or refuses
 * when its bytes are not an image it can decode or could not be read at all. A Photo Picker video, by its bytes or the provider's type, is a `video` item, which the
 * preparer transcodes. The bytes of a pick are never a reason to send them unchanged: only
 * the animation marks and the user's own "send as file" are (the attachments protocol, "Photo Picker's own location
 * redaction is not relied on"). Every document-picker pick is a `file`, so nothing of it is read
 * here beyond what the provider says about it.
 *
 * A Photo Picker video longer than [MediaLimits.MAX_VIDEO_DURATION_MS], as the transcoder's probe
 * reads it, is refused here with "This video is too long (max 15 min)", before its row
 * exists; one the probe cannot read goes on, and the preparer refuses it.
 *
 * A pick the provider reports longer than [FeaturesLimits.MAX_PADDED_SIZE] could never be sent
 * (`padded_size` is never below `size`), so it is refused here with "This file is too large"
 * rather than failing in its bubble. A Photo Picker video is the exception: what is sent is
 * its transcoded output, whose bitrate is set to fit, so its own size refuses nothing and
 * only its length does.
 */
class ClassifyPickedAttachmentsUseCase @Inject constructor(
    private val pickedSources: PickedSourceRepository,
) : UseCase<ClassifyPickedAttachmentsParams, ClassifiedPicks> {

    override suspend operator fun invoke(params: ClassifyPickedAttachmentsParams): ClassifiedPicks {
        val items = mutableListOf<ClassifiedPick>()
        val tooLarge = mutableListOf<String>()
        val tooLong = mutableListOf<String>()
        for (uri in params.uris) {
            if (uri.isBlank()) continue
            val source = pickedSources.inspect(uri)
            if (source.kind == PickedSourceKind.DECLINED) continue
            val item = when {
                !params.fromPhotoPicker -> OutgoingAttachment(uri, AttachmentKind.FILE)
                source.kind == PickedSourceKind.VIDEO_AS_FILE -> OutgoingAttachment(uri, AttachmentKind.FILE, sentAsFile = true)
                source.kind == PickedSourceKind.ANIMATED_IMAGE && source.isOverAnimatedCap() -> OutgoingAttachment(uri, AttachmentKind.FILE, sentAsFile = true)
                source.kind == PickedSourceKind.VIDEO -> OutgoingAttachment(uri, AttachmentKind.VIDEO)
                else -> OutgoingAttachment(uri, AttachmentKind.IMAGE)
            }
            // A video is sent as its transcoded output, sized to fit, so only its length can refuse it
            if (item.kind == AttachmentKind.VIDEO) {
                if (pickedSources.isTooLongVideo(uri)) {
                    tooLong += uri
                    continue
                }
            } else if (source.size != null && source.size > FeaturesLimits.MAX_PADDED_SIZE) {
                tooLarge += uri
                continue
            }
            items += ClassifiedPick(item, source.displayName, source.size, animated = source.kind == PickedSourceKind.ANIMATED_IMAGE && item.kind == AttachmentKind.IMAGE)
        }
        return ClassifiedPicks(items, tooLarge, tooLong)
    }
}

/** An animation the provider says is over the most an animated image may come to. */
private fun PickedSource.isOverAnimatedCap(): Boolean = size != null && size > AnimatedImageTypes.MAX_BYTES
