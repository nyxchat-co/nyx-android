package com.nyx.nyxchat.domain.auth

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Thrown by [KeyGate.requireOpen] when a key is asked for while the gate is closed. It carries the
 * [site] that asked and nothing else, in debug and release builds alike.
 */
class KeyGateClosedException(val site: KeyGate.Site) : RuntimeException("Key gate closed: ${site.name}")

/** True when [KeyGateClosedException] is this failure or anywhere in its causes. */
fun Throwable.isLockRefusal(): Boolean = generateSequence(this) { it.cause }.any { it is KeyGateClosedException }

/**
 * A one-shot [read] for a screen, or [whenLocked] when the lock closes the database under it. The
 * screen is on its way out then, and nothing catches what its effects throw. Any other failure goes on.
 */
suspend inline fun <T> unlessLocked(whenLocked: T, read: suspend () -> T): T = try {
    read()
} catch (e: Exception) {
    if (!e.isLockRefusal()) throw e
    currentCoroutineContext().ensureActive()
    whenLocked
}
