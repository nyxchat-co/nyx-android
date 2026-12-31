package com.nyx.nyxchat.domain.transfer

/** Why this device was erased, where Welcome says so after the restart. */
enum class WipeNotice {
    /** Its account moved to another phone. */
    PhoneErased,

    /** It was joining an account as a linked device, and the join did not finish. */
    LinkUnfinished,

    /** The same, because this device had no room for the account. */
    LinkNoSpace,
}

/**
 * A one-shot note that survives the restart after the device was erased, so Welcome can say so.
 * It sits outside everything the wipe deletes: the wipe runs first, then [mark].
 */
interface ErasedNoticeStore {
    fun mark(notice: WipeNotice)

    /** The notice once after [mark], then null. */
    fun consume(): WipeNotice?
}
