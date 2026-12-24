package com.nyx.nyxchat.domain.auth

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList

/**
 * Thrown by [KeyGate.requireOpen] when a key is asked for while the gate is closed. It carries the
 * [site] that asked and nothing else, in debug and release builds alike.
 */
class KeyGateClosedException(val site: KeyGate.Site) : RuntimeException("Key gate closed: ${site.name}")

/**
 * True when [KeyGateClosedException] is this failure or anywhere in its causes, or when
 * [ChatsRefusedException] is: a database that cannot be read ends the session as the lock does.
 */
fun Throwable.isLockRefusal(): Boolean = generateSequence(this) { it.cause }.any { it is KeyGateClosedException || it is ChatsRefusedException }

/** The [ChatsDamagedException] among this failure and its causes. */
fun Throwable.chatsDamage(): ChatsDamagedException? = generateSequence(this) { it.cause }.firstNotNullOfOrNull { it as? ChatsDamagedException }

/** The first value of a database Flow. One that ends with none was ended by the lock, and so this read fails with its refusal. */
suspend fun <T> Flow<T>.firstOrRefusal(): T = take(1).toList().ifEmpty { throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) }.single()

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
