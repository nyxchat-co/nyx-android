package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.attachments.export.ExportDirectory
import com.nyx.nyxchat.data.attachments.view.AttachmentMemoryCache
import dagger.Lazy
import javax.inject.Inject

class AndroidDecryptedMedia @Inject constructor(
    private val imageCache: Lazy<AttachmentMemoryCache>,
    private val exports: Lazy<ExportDirectory>,
) : DecryptedMedia {
    override suspend fun clear() {
        imageCache.get().clear()
        exports.get().empty()
    }
}
