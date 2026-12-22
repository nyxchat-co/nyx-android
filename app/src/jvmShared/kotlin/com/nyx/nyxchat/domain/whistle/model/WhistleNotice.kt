package com.nyx.nyxchat.domain.whistle.model

/**
 * Why a whistle thread's message or open has not left yet, for the notice the thread shows
 * under its header. Nothing is shown while the link works.
 */
sealed interface WhistleNotice {
    /**
     * Tor is not ready: the message is saved, and goes once it is. [stalled] is true once the wait
     * has gone on for [com.nyx.nyxchat.constants.AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS], when the thread
     * offers the way to the Tor settings.
     */
    data class WaitingForTor(val stalled: Boolean = false) : WhistleNotice

    /** The newsroom answered `busy`: its open is tried again at [retryAtMs] (epoch ms). */
    data class Busy(val retryAtMs: Long) : WhistleNotice
}
