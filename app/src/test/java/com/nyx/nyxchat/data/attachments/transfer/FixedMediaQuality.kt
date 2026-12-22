package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.repository.MediaQualityRepository

/** A [MediaQualityRepository] held in memory: [current] is what Settings says, and [reads] counts the times it was asked. */
class FixedMediaQuality(var current: MediaQuality = MediaQuality.STANDARD) : MediaQualityRepository {
    var reads = 0
        private set

    override fun quality(): MediaQuality {
        reads++
        return current
    }

    override fun setQuality(quality: MediaQuality) {
        current = quality
    }
}
