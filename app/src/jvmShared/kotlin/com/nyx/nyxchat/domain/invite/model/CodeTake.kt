package com.nyx.nyxchat.domain.invite.model

import com.nyx.nyxchat.domain.model.InviteKeys

/** What entering a one-time code came to at the mediator. */
sealed interface CodeTake {
    /** The invite the code carried: its DID and nonce, its keys and its ML-KEM key, which already hashes to the keys' `kh`. */
    class Taken(val did: String, val nonce: String, val keys: InviteKeys, val kem: ByteArray) : CodeTake {
        override fun toString(): String = "Taken"
    }

    /** The code is not valid or was used: expired, taken by someone else, dropped, or a slot that does not commit to the code. All the same to the person. */
    data object Invalid : CodeTake

    /** Over the mediator's limit; the same code may be tried after [retryAfterS] seconds, when it said. */
    data class RateLimited(val retryAfterS: Long?) : CodeTake

    /** The mediator could not be reached or does not serve slots; nothing says the code is bad. */
    data object Unavailable : CodeTake
}
