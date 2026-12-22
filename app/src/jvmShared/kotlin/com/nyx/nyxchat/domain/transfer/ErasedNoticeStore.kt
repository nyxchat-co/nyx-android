package com.nyx.nyxchat.domain.transfer

/**
 * A one-shot note that survives the restart after the phone was erased, so Welcome can say so.
 * It sits outside everything the wipe deletes: the wipe runs first, then [mark].
 */
interface ErasedNoticeStore {
    fun mark()

    /** True once after [mark], then false. */
    fun consume(): Boolean
}
