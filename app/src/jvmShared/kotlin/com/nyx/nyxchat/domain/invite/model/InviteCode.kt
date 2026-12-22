package com.nyx.nyxchat.domain.invite.model

/** A one-time word code just made: the nonce of its invite and the eight words to show. The words never reach a log. */
class InviteCode(val nonce: String, val words: List<String>) {
    override fun toString(): String = "InviteCode"
}
