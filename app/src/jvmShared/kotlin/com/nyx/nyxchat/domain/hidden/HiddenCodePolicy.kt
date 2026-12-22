package com.nyx.nyxchat.domain.hidden

/** What a secret code may be. */
object HiddenCodePolicy {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8

    /**
     * How many distinct wrong candidates of a code's shape [HiddenCodeRepository.matches] answers
     * in one unlocked session before it answers false to everything until the next lock. The same
     * wrong candidate typed again does not count, and neither does a query that is not a code's shape.
     */
    const val MAX_FAILED_GUESSES = 20

    /** Four to eight ASCII digits. */
    fun isValid(code: String): Boolean = code.length in MIN_LENGTH..MAX_LENGTH && code.all { it in '0'..'9' }
}
