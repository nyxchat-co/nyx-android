package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.dao.StartedDownload
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadRule
import com.nyx.nyxchat.domain.model.ConversationType
import javax.inject.Inject

/**
 * Which started downloads wait, for an unmetered network or for a new mailbox that writes nothing yet ([NewMailboxWait]), so that
 * no mailbox is dialled for one meanwhile: the dial would fetch nothing, and would come again every few minutes until that changed.
 */
class HeldDownloads @Inject constructor(
    private val policy: AutoDownloadPolicy,
    private val conditions: DownloadConditions,
    private val tapped: TappedDownloads,
    private val waits: dagger.Lazy<NewMailboxWait>? = null,
) {
    suspend fun held(download: StartedDownload): Boolean {
        // The sweep owes such a mailbox a turn of its own once its wait is over
        if (waits?.get()?.holdsSealing(download.did) == true) return true
        // What the person tapped goes on over any network
        if (conditions.network.value == DownloadNetwork.UNMETERED || download.itemId in tapped) return false
        val conversation = ConversationType.entries.firstOrNull { it.name == download.conversationType } ?: return false
        val kind = AttachmentKind.entries.firstOrNull { it.name == download.kind } ?: return false
        return policy.rule(conversation, kind, download.paddedSize) == AutoDownloadRule.UNMETERED_ONLY
    }
}
