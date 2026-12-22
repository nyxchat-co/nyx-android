package com.nyx.nyxchat.domain.linkpreview.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSettingRepository
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds the preview of a link the user typed (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * The one gate in front of the fetcher: nothing is fetched in a whistle thread, where no preview
 * is ever built or shown, nothing is fetched while the setting is off, and nothing is fetched while
 * the system reports no network at all: the composer would otherwise show a loading mark until the
 * fetch timed out, offline. Each answers null; the system's report is a hint, and the fetch itself
 * still fails soft when it is wrong.
 */
@Singleton
class BuildLinkPreviewUseCase @Inject constructor(
    private val setting: LinkPreviewSettingRepository,
    private val source: LinkPreviewSource,
    private val network: NetworkConnectivityRepository,
) : UseCase<BuildLinkPreviewUseCase.Params, LinkPreview?> {

    /** @property isWhistle the draft is in a whistle thread. */
    data class Params(val url: String, val isWhistle: Boolean) {
        // Fixed text only: the address is what this app keeps out of logs
        override fun toString(): String = "Params(isWhistle=$isWhistle)"
    }

    override suspend operator fun invoke(params: Params): LinkPreview? {
        if (params.isWhistle || !setting.isEnabled()) return null
        if (network.networkStatus.value == NetworkStatus.NO_CONNECTION) return null
        return source.fetch(params.url)
    }
}
