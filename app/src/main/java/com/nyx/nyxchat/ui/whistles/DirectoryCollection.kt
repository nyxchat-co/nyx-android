package com.nyx.nyxchat.ui.whistles

import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

/** Collects the directory stream for a screen; a failing stream is logged under [tag] and handed to [onFailure]. */
internal suspend fun Flow<OrgDirectory?>.collectDirectory(
    tag: String,
    onFailure: () -> Unit,
    onDirectory: (OrgDirectory?) -> Unit,
) {
    catch { throwable ->
        Logger.w(tag, "Directory stream failed", throwable)
        onFailure()
    }.collect { onDirectory(it) }
}
