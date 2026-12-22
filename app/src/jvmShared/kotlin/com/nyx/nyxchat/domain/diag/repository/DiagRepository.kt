package com.nyx.nyxchat.domain.diag.repository

import com.nyx.nyxchat.domain.diag.model.DiagPreview
import com.nyx.nyxchat.domain.diag.model.DiagUpload
import kotlinx.coroutines.flow.StateFlow

/** The diagnostic log and the one report that may be on its way. A report goes out only when [send] is called. */
interface DiagRepository {
    val upload: StateFlow<DiagUpload>

    /** The report as it would be sealed now. */
    suspend fun preview(): DiagPreview

    /** Seals the report, empties the log and queues the upload over Tor. A report already queued stays the one. */
    suspend fun send()

    suspend fun clear()
}
