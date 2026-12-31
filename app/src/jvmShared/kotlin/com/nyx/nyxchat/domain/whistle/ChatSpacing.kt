package com.nyx.nyxchat.domain.whistle

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.delay
import java.security.SecureRandom
import javax.inject.Inject
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * The wait between one chat and the next of an act on several (`docs/protocols/mailboxes.md`). At Maximum each chat has a
 * mailbox of its own, and a forward, a delete or a round of invites that went to all of them at once would tie them together
 * in time: each follows the one before it after a gap of 2 to 30 s ([catchUpGap]). Below Maximum there is no wait.
 */
class ChatSpacing(private val maximum: () -> Boolean, private val random: Random) {

    @Inject
    constructor(mode: MaxAnonymityMode) : this(mode::isOn, SecureRandom().asKotlinRandom())

    /** Waits before the next chat of one act. */
    suspend fun next() {
        if (maximum()) delay(catchUpGap(random))
    }
}
