package com.nyx.nyxchat.domain.rebind

/**
 * How far the move of the existing direct chats has got: [moved] of [total], and [waiting] of the rest wait for the contact to answer. At the maximum
 * level that is the move onto mailboxes; below it, when [back] is set, the move of the chats on a mailbox back to the main account.
 * [quiet] of the rest were asked and did not follow: the contact has not answered for two weeks, or the mediator refused the last attempt.
 */
data class RebindProgress(val moved: Int, val total: Int, val waiting: Int = 0, val back: Boolean = false, val quiet: Int = 0) {
    /** Every chat left to move waits for its contact, so no move of ours is due in the coming days. */
    val onlyWaiting: Boolean get() = waiting > 0 && moved + waiting == total

    /** Every chat left to move is a [quiet] one. */
    val onlyQuiet: Boolean get() = quiet > 0 && moved + quiet == total

    /**
     * What the strip above the chat list shows: the move without the [quiet] chats, whose contact may never follow and would keep it there
     * for good; null when no other chat is left to move.
     */
    fun inStrip(): RebindProgress? = copy(total = total - quiet, quiet = 0).takeIf { it.moved < it.total }
}

/** Where the move of the existing chats stands. */
interface RebindProgressSource {
    suspend fun progress(): RebindProgress
}
