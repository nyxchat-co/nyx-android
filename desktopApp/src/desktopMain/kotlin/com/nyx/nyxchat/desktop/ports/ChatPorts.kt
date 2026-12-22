package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget
import com.nyx.nyxchat.domain.attachment.repository.CameraVideoRepository
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.model.LinkPreview
import javax.inject.Inject
import javax.inject.Singleton

/** The desktop does not fetch the page of a link yet; the phones do, with `LinkPreviewFetcher`. */
@Singleton
class NoLinkPreviews @Inject constructor() : LinkPreviewSource {
    override suspend fun fetch(url: String): LinkPreview? = null
}

/** There is no camera on the desktop, so no video is ever recorded. */
@Singleton
class NoCameraVideos @Inject constructor() : CameraVideoRepository {
    override suspend fun newRecording(): CameraVideoTarget? = null

    override suspend fun finish(sourceUri: String): Long? = null

    override fun discard(sourceUri: String) = Unit
}

