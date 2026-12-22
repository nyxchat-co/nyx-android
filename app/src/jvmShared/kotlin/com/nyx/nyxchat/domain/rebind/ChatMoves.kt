package com.nyx.nyxchat.domain.rebind

/** Our own move of a direct chat that the contact has not answered yet, as the receiving half of a `did-rebind` needs to see it. */
interface ChatMoves {
    /** Runs [block] while no move of ours starts, so what it reads of our moves still holds when it acts on them. */
    suspend fun <T> holdingMoves(block: suspend () -> T): T

    /** Our move of [conversationId] whose rebind went out and has no answer yet, or null when there is none. */
    suspend fun unanswered(conversationId: String): ChatMove?

    /** Gives up our unanswered move of [conversationId]: the chat stays on its DID and moves again later. Called inside [holdingMoves]. */
    suspend fun giveUp(conversationId: String)

    companion object {
        val None = object : ChatMoves {
            override suspend fun <T> holdingMoves(block: suspend () -> T): T = block()

            override suspend fun unanswered(conversationId: String): ChatMove? = null

            override suspend fun giveUp(conversationId: String) = Unit
        }
    }
}

/** A move of ours from [oldDid] to the mailbox [newDid]. */
data class ChatMove(val oldDid: String, val newDid: String)
