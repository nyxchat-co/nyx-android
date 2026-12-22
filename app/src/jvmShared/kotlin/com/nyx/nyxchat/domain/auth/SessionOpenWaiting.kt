package com.nyx.nyxchat.domain.auth

/**
 * Suspends until Navia has opened, which only the PIN does. The start of the storage
 * work waits on it before the pass that is due, as the transfer layer runs its PIN work only after
 * the Navia initialise has succeeded ([AuthenticationStateManager]): the shell shows as soon as the
 * PIN is accepted, a moment before Navia is ready, and a pass that asked then would find no session
 * and not be asked again. `AuthenticationStateManager` implements it, and the use case reaches it
 * through this port, so it can be tested with a fake.
 */
fun interface SessionOpenWaiting {
    /**
     * Returns at once when Navia is open. It reads Navia's state alone: Navia stays open from a lock
     * until the close runs, so a return does not mean the session is unlocked, and the work after it
     * checks that itself (`AutoDeleteJob.run()` checks `checkSessionUsable()` again). A Navia that
     * failed to open ([com.nyx.nyxchat.domain.usecase.navia.NaviaInitializer.NaviaState.Error]) or
     * is closed does not release it: the wait stays parked until a later PIN opens Navia or the
     * caller is cancelled. It never polls.
     *
     * @throws kotlinx.coroutines.CancellationException when the caller is cancelled first.
     */
    suspend fun waitUntilSessionOpen()
}
