package com.nyx.nyxchat.domain.hidden.repository

import com.nyx.nyxchat.domain.hidden.HiddenCodePolicy

/**
 * The secret code that reveals the hidden chats: typed into the chat-list search, where a right
 * code shows one "Hidden chats" row and a wrong one behaves exactly like any other query.
 *
 * A hide and a tap on a hidden note to self ask for it too, in a one-field sheet that shares the
 * guess budget of the search.
 *
 * The code is a UI gate behind the PIN, not a second encryption layer: the hidden flag sits in the
 * same encrypted database, and whoever has the PIN can replace the code ([setCode]).
 */
interface HiddenCodeRepository {
    /**
     * True when [candidate] is the code. Does the same work for every candidate, whatever its
     * shape and whether or not a code is set: one row read (or a stand-in), one tag, one
     * constant-time compare. Never throws and never logs. After [HiddenCodePolicy.MAX_FAILED_GUESSES]
     * distinct wrong digit candidates in one unlocked session it answers false until the next lock.
     */
    suspend fun matches(candidate: String): Boolean

    /** True when a code is set. Asked when a hide or a hidden note to self is opened, to choose between the code sheet and the PIN that sets a code. */
    suspend fun isSet(): Boolean

    /**
     * Sets the code, replacing the one before, and hides [hide] in the same transaction, so a
     * first hide never leaves a code without its chat or a hidden chat without a code.
     *
     * @throws IllegalArgumentException when [code] is not [HiddenCodePolicy.isValid]
     */
    suspend fun setCode(code: String, hide: List<String> = emptyList())

    /**
     * Removes the code and unhides every hidden conversation in the same transaction, so no chat is
     * left hidden behind a code that no longer exists. The caller asks the PIN first.
     */
    suspend fun removeCode()
}
