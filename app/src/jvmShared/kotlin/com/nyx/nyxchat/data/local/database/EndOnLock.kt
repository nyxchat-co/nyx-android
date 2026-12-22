package com.nyx.nyxchat.data.local.database

import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.auth.isLockRefusal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

/**
 * Ends this Flow without a failure when the database is locked under it.
 *
 * The database drops its passphrase at the lock, so a DAO Flow told of a change after that
 * re-queries into the key gate's refusal ([KeyGateClosedException], anywhere in the cause chain)
 * and would end with it, into whatever scope collects it. This completes the Flow instead: after
 * the PIN the signed-in screens are built again and subscribe again. Any other failure goes on.
 *
 * Every Flow a DAO returns is exposed through this, at the point it first leaves the DAO
 * (`DaoFlowEndOnLockTest` fails the build for one that is not). A one-shot read (`first()`) is not: it
 * should fail with the refusal, not return as if there were no data.
 */
fun <T> Flow<T>.endOnLock(): Flow<T> = catch { failure ->
    if (!failure.isLockRefusal()) throw failure
}
