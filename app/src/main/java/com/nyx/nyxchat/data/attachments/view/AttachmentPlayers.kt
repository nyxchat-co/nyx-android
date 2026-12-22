package com.nyx.nyxchat.data.attachments.view

import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The players [AttachmentPlayerFactory] built and nothing has released yet (`docs/protocols/attachments.md`, "On the device",
 * the attachments protocol). The app lock pauses and releases every one of them ([releaseAll]); a screen done with
 * its player releases it through [release], which forgets it. A screen that outlives the lock
 * finds its player already released: [release] then leaves it alone, so no player is released
 * twice.
 *
 * Each player is called on its application looper: at once when the caller is on that looper,
 * posted to it otherwise. Safe to call from any thread.
 */
@Singleton
class AttachmentPlayers @Inject constructor() {

    private val players = LinkedHashSet<ExoPlayer>()

    /** How many players are held. */
    internal val size: Int
        get() = synchronized(players) { players.size }

    internal fun register(player: ExoPlayer) {
        synchronized(players) { players += player }
    }

    /** Releases [player], which its screen no longer shows, and forgets it; one no longer held was released already. */
    fun release(player: ExoPlayer) {
        val held = synchronized(players) { players.remove(player) }
        if (held) onApplicationLooper(player) { player.release() }
    }

    /** The app lock's part: pauses every player held, releases it and forgets it. */
    fun releaseAll() {
        val held = synchronized(players) { players.toList().also { players.clear() } }
        held.forEach { player ->
            onApplicationLooper(player) {
                player.pause()
                player.release()
            }
        }
    }

    private fun onApplicationLooper(player: ExoPlayer, block: () -> Unit) {
        val looper = player.applicationLooper
        if (Looper.myLooper() == looper) block() else Handler(looper).post(block)
    }
}
