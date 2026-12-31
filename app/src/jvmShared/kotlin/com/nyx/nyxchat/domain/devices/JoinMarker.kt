package com.nyx.nyxchat.domain.devices

/** How far a join that has not ended got, as the disk has it. */
enum class JoinStage {
    /** A code was shown. No main device has a pair with this device. */
    CODE,

    /** A main device made the pair and may list this device; nothing of its account is here. */
    PAIRED,

    /** The account may be here, whole or in part. */
    FILED,
}

/**
 * The mark of a join that has not ended, kept where it is read before the PIN. While it is there this install is no linked device,
 * whatever the setup flag and the key vault say: the join starts over from the code. An install that never joined, one whose join is
 * complete and one from a version without the mark have none.
 */
interface JoinMarker {

    /** Null when no join is pending. */
    fun stage(): JoinStage?

    /** False when [stage] did not reach the disk: the step it announces must not be taken. */
    fun mark(stage: JoinStage): Boolean

    /** Nothing of a join is left here. False when the mark is still on the disk. */
    fun clear(): Boolean

    /**
     * The join is complete: the mark goes, and the message history of the account is owed from the same write on ([HistoryArrival]).
     * False when that did not reach the disk: the join is still pending.
     */
    fun finish(): Boolean
}
