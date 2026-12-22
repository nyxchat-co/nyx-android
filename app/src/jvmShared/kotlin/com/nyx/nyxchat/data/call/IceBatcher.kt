package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.model.IceCandidate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The `ice` batches of `docs/protocols/calls.md`, "Media": our relay candidates gathered after a description went
 * out, flushed [CallConstants.ICE_BATCH_WINDOW_MS] after a batch's first candidate, at once at
 * [CallConstants.MAX_ICE_CANDIDATES], or at gathering complete. `CallManager` sends each batch as
 * one `ice` message.
 *
 * A batch carries the ufrag of the description that went out. Candidates that description
 * already held, candidates already batched, candidates whose own `ufrag` attribute names another
 * description, and candidates longer than [CallConstants.MAX_CANDIDATE_CHARS] are not sent.
 * Nothing is held before [open] or after [close].
 *
 * Candidates arrive already through the sender's filter. [onBatch] runs on [scope]'s dispatcher
 * or on the caller's thread; the engine runs both on its own serial dispatcher.
 */
internal class IceBatcher(private val scope: CoroutineScope, private val onBatch: (ufrag: String, candidates: List<IceCandidate>) -> Unit) {
    private var ufrag: String? = null
    private val sent = HashSet<String>()
    private val pending = ArrayList<IceCandidate>()
    private var timer: Job? = null

    /**
     * The description whose ufrag is [ufrag] went out holding the candidates named by
     * [inDescription] (their [CandidateLine.key]s). A batch still pending for an earlier
     * description is dropped.
     */
    fun open(ufrag: String, inDescription: Set<String>) {
        cancelTimer()
        pending.clear()
        sent.clear()
        sent += inDescription
        this.ufrag = ufrag
    }

    fun add(candidate: IceCandidate) {
        val current = ufrag ?: return
        if (candidate.candidate.length > CallConstants.MAX_CANDIDATE_CHARS) return
        val line = RelayCandidates.parse(candidate.candidate) ?: return
        if (line.ufrag != null && line.ufrag != current) return
        if (!sent.add(line.key)) return
        pending += candidate
        if (pending.size >= CallConstants.MAX_ICE_CANDIDATES) {
            flush()
        } else if (timer == null) {
            timer = scope.launch {
                delay(CallConstants.ICE_BATCH_WINDOW_MS)
                timer = null
                flush()
            }
        }
    }

    /** Native gathering completed: the pending batch goes now. */
    fun gatheringComplete() = flush()

    /** The call closed: the pending batch is dropped and nothing more is batched. */
    fun close() {
        cancelTimer()
        pending.clear()
        sent.clear()
        ufrag = null
    }

    private fun flush() {
        cancelTimer()
        val current = ufrag ?: return
        if (pending.isEmpty()) return
        val batch = pending.toList()
        pending.clear()
        onBatch(current, batch)
    }

    private fun cancelTimer() {
        timer?.cancel()
        timer = null
    }
}
