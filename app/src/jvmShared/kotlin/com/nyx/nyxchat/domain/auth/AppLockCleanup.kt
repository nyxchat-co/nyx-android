package com.nyx.nyxchat.domain.auth

/**
 * Work that runs at the app lock, the moment its deadline passes (`docs/protocols/push.md`, "What a woken app does",
 * `docs/protocols/attachments.md`, "On the device"): cancelling transfers, releasing players, clearing the image memory
 * cache, emptying the export directory.
 *
 * Implementations are bound into a set (`@IntoSet`). [AuthenticationStateManager] resolves the set
 * only when a lock fires, so a cleanup may depend on the database without building it at process
 * start. Each one starts once per lock, on the main thread, right before the session close, and
 * the close does not wait for [onLocked] to return. So [onLocked] does its time-critical work
 * (cancelling jobs, releasing players, clearing in-memory state) before its first suspension, and
 * its suspending rest (deleting files on a background dispatcher, joining what it cancelled) runs
 * alongside the close, with the socket and Navia possibly closed already. A PIN or a logout that
 * lands first cancels a cleanup still running. A cleanup that throws, a `CancellationException` of
 * its own included, is logged by its type and stops neither the other cleanups nor the close.
 *
 * A cleanup leaves the message notifications in the shade, and so calls no
 * `IncomingNotificationsClearer`: they wait there until the user is past the PIN and on the list
 * that shows them (`docs/protocols/push.md`, "What a woken app does"). Only a logout takes them out.
 */
interface AppLockCleanup {
    suspend fun onLocked()
}
