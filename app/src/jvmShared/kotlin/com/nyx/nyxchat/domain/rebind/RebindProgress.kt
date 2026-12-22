package com.nyx.nyxchat.domain.rebind

/**
 * How far the move of the existing direct chats has got: [moved] of [total], and [waiting] of the rest wait for the contact to answer. At the maximum
 * level that is the move onto mailboxes; below it, when [back] is set, the move of the chats on a mailbox back to the main account.
 */
data class RebindProgress(val moved: Int, val total: Int, val waiting: Int = 0, val back: Boolean = false) {
    /** Every chat left to move waits for its contact, so no move of ours is due in the coming days. */
    val onlyWaiting: Boolean get() = waiting > 0 && moved + waiting == total
}

/** Where the move of the existing chats stands. */
interface RebindProgressSource {
    suspend fun progress(): RebindProgress
}
