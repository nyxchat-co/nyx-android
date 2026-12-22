package com.nyx.nyxchat.data.attachments

import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [AttachmentSources] over every kind of source an item is prepared from: a provider's
 * `content://` URI goes to [ContentResolverAttachmentSources], a frame the in-app camera kept in
 * memory ([CapturedFrames.SCHEME]) to [CapturedFrames], and a video the in-app camera recorded
 * ([CameraVideos.SCHEME]) to [CameraVideos]. The composer, the item's row and the preparer address
 * them all the same way.
 *
 * Neither of the camera's sources has a lasting grant, since neither survives the process
 * ([keepGrant] says so), and releasing one drops the frame from memory or deletes the recording.
 */
@Singleton
class CapturedFrameSources @Inject constructor(
    private val provider: ContentResolverAttachmentSources,
    private val frames: CapturedFrames,
    private val videos: CameraVideos,
) : AttachmentSources {

    override fun keepGrant(uri: String): Boolean = when {
        CapturedFrames.isCaptureUri(uri) || CameraVideos.isCameraVideoUri(uri) -> false
        else -> provider.keepGrant(uri)
    }

    override fun releaseGrant(uri: String) = when {
        CapturedFrames.isCaptureUri(uri) -> frames.release(uri)
        CameraVideos.isCameraVideoUri(uri) -> videos.release(uri)
        else -> provider.releaseGrant(uri)
    }

    override fun isGranted(uri: String): Boolean = when {
        CapturedFrames.isCaptureUri(uri) -> frames.isKept(uri)
        CameraVideos.isCameraVideoUri(uri) -> videos.isKept(uri)
        else -> provider.isGranted(uri)
    }

    override fun describe(uri: String): SourceDescription = when {
        CapturedFrames.isCaptureUri(uri) -> SourceDescription(displayName = null, mediaType = frames.mediaTypeOf(uri), size = frames.sizeOf(uri))
        CameraVideos.isCameraVideoUri(uri) -> SourceDescription(displayName = null, mediaType = CameraVideos.MEDIA_TYPE, size = videos.sizeOf(uri))
        else -> provider.describe(uri)
    }

    override fun open(uri: String): InputStream = when {
        CapturedFrames.isCaptureUri(uri) -> frames.open(uri)
        CameraVideos.isCameraVideoUri(uri) -> videos.open(uri)
        else -> provider.open(uri)
    }
}
