package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.linkpreview.usecase.BuildLinkPreviewUseCase
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The link preview of the composer's draft: which link it follows, the load of its card, and what
 * each link of this draft came to.
 */
internal class LinkPreviewLoader(
    private val chat: ChatSession,
    private val buildLinkPreviewUseCase: BuildLinkPreviewUseCase,
) {
    /** The load of the preview of the draft's first link, waiting out the debounce first. */
    private var linkPreviewJob: Job? = null

    /** What each link of this draft came to, a miss as null, so a link is loaded once per draft. */
    private val loadedPreviews = HashMap<String, LinkPreview?>()

    /** The links of this draft whose preview the user closed. */
    private val dismissedPreviews = HashSet<String>()

    /**
     * Follows the draft's first https link (`LinkDetector.firstHttpsUrl`). A new link is loaded
     * after [LINK_PREVIEW_DEBOUNCE_MS] without typing, once per link per draft; a link that leaves
     * the draft cancels its load and drops its state. Nothing happens in a whistle thread or before
     * the conversation has loaded, where nothing may be fetched. The use case checks the setting.
     */
    fun onDraftChanged(text: String) {
        val state = chat.state.value
        val url = if (state.conversation == null || state.isWhistle) null else LinkDetector.firstHttpsUrl(text)
        if (url == null) {
            clear()
            return
        }
        if (state.linkPreviewDraft?.url == url) return
        linkPreviewJob?.cancel()
        linkPreviewJob = null
        when {
            url in dismissedPreviews -> chat.state.update { it.copy(linkPreviewDraft = LinkPreviewDraft.Dismissed(url)) }
            loadedPreviews.containsKey(url) -> {
                val preview = loadedPreviews[url]
                chat.state.update { it.copy(linkPreviewDraft = preview?.let { ready -> LinkPreviewDraft.Ready(url, ready) }) }
            }
            else -> {
                chat.state.update { it.copy(linkPreviewDraft = null) }
                linkPreviewJob = chat.scope.launch {
                    delay(LINK_PREVIEW_DEBOUNCE_MS)
                    chat.state.update { it.copy(linkPreviewDraft = LinkPreviewDraft.Loading(url)) }
                    val preview = try {
                        buildLinkPreviewUseCase(BuildLinkPreviewUseCase.Params(url, isWhistle = chat.state.value.isWhistle))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Fixed text: the address and the page's words stay out of the log
                        Logger.w(TAG, "Link preview failed: ${e.javaClass.simpleName}")
                        null
                    }
                    loadedPreviews[url] = preview
                    chat.state.update { it.copy(linkPreviewDraft = preview?.let { ready -> LinkPreviewDraft.Ready(url, ready) }) }
                }
            }
        }
    }

    /** The X of the composer's preview: no preview for this link in this draft. */
    fun dismiss() {
        val url = chat.state.value.linkPreviewDraft?.url ?: return
        linkPreviewJob?.cancel()
        linkPreviewJob = null
        dismissedPreviews.add(url)
        chat.state.update { it.copy(linkPreviewDraft = LinkPreviewDraft.Dismissed(url)) }
    }

    /** Forgets the draft's preview, its cache and its dismissals; cancels a load under way. */
    fun clear() {
        linkPreviewJob?.cancel()
        linkPreviewJob = null
        loadedPreviews.clear()
        dismissedPreviews.clear()
        if (chat.state.value.linkPreviewDraft != null) chat.state.update { it.copy(linkPreviewDraft = null) }
    }

    companion object {
        /** How long typing must pause before the first link of the draft is loaded for its preview. */
        internal const val LINK_PREVIEW_DEBOUNCE_MS = 600L
    }
}
