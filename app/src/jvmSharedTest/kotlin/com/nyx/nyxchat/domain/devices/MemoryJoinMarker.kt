package com.nyx.nyxchat.domain.devices

/** [JoinMarker] in memory. [writable] false is a disk that takes nothing. */
class MemoryJoinMarker(private var stage: JoinStage? = null) : JoinMarker {
    var writable = true

    /** Runs before a stage is written. */
    var onMark: (JoinStage) -> Unit = {}

    override fun stage() = stage

    override fun mark(stage: JoinStage): Boolean {
        onMark(stage)
        if (writable) this.stage = stage
        return writable
    }

    override fun clear(): Boolean {
        if (writable) stage = null
        return writable
    }

    override fun finish() = clear()
}
