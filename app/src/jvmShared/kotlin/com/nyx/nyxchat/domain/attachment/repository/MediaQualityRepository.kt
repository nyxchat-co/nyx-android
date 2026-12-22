package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.MediaQuality

/**
 * The media quality the user chose in Settings (`docs/protocols/attachments.md`, "On the device"), kept on the device. Each
 * photo and video reads it when its preparation starts, so a change reaches the next item prepared,
 * and one already encrypted keeps what it was prepared with.
 */
interface MediaQualityRepository {
    /** The chosen level; [MediaQuality.DEFAULT] when none was chosen or the stored value is not one this build knows. */
    fun quality(): MediaQuality

    fun setQuality(quality: MediaQuality)
}
