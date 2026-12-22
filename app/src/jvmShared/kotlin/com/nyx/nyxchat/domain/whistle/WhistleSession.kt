package com.nyx.nyxchat.domain.whistle

/**
 * The life of the whistle links within a signed-in session: they follow the session, and nothing of
 * a whistle runs outside it. Implemented by the data layer; the session's owner starts and ends it.
 */
interface WhistleSession {
    /** The session's handlers are registered: start following the app's visibility. */
    fun onSessionOpen()

    /**
     * The session ends (lock, logout, wipe): every link's origin is retired, every socket closed and
     * Tor stopped. Returns once Tor has stopped.
     */
    suspend fun onSessionClosed()
}
