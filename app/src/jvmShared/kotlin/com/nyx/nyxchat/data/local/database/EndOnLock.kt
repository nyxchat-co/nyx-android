package com.nyx.nyxchat.data.local.database

import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.auth.chatsDamage
import com.nyx.nyxchat.domain.auth.isLockRefusal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retry

/**
 * Ends this Flow without a failure when the database is locked under it.
 *
 * The database drops its passphrase at the lock, so a DAO Flow told of a change after that
 * re-queries into the key gate's refusal ([KeyGateClosedException], anywhere in the cause chain)
 * and would end with it, into whatever scope collects it. This completes the Flow instead: after
 * the PIN the signed-in screens are built again and subscribe again. Any other failure goes on.
 *
 * It ends for a damaged page of its own too, but not for one that another query met: it asks again,
 * on the connection that replaced the one they shared.
 *
 * Every Flow a DAO returns is exposed through this, at the point it first leaves the DAO
 * (`DaoFlowEndOnLockTest` fails the build for one that is not). A one-shot read (`first()`) is not: it
 * should fail with the refusal, not return as if there were no data.
 */
fun <T> Flow<T>.endOnLock(): Flow<T> = flow {
    var replaced = 0
    emitAll(onEach { replaced = 0 }.retry { it.chatsDamage()?.elsewhere == true && ++replaced <= MAX_REPLACED_CONNECTIONS })
}.catch { failure -> if (!failure.isLockRefusal()) throw failure }

private const val MAX_REPLACED_CONNECTIONS = 5
