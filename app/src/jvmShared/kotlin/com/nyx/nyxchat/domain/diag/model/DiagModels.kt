package com.nyx.nyxchat.domain.diag.model

/** How many days of events the log keeps, and so the longest span a report covers. */
const val DIAG_RETENTION_DAYS = 7

/** The plaintext of a report: [header] as it will be written, then one [lines] entry per event, covering the last [days] days. */
data class DiagPreview(val header: String, val lines: List<String>, val days: Int = DIAG_RETENTION_DAYS)

/** Where the report the person sent stands. [code] is the id they quote to support, `XXXXX-XXXXX`. */
sealed interface DiagUpload {
    data object Idle : DiagUpload

    /** Sealed and waiting for Tor; [waitingForTor] after a pass that found Tor not ready or the mediator busy. */
    data class Queued(val code: String, val waitingForTor: Boolean) : DiagUpload

    data class Sent(val code: String) : DiagUpload
}
