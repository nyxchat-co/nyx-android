package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the mediator DID in the account row of the encrypted database and mints it with Navia on
 * first use. The [accountDao] is a [Lazy], so building this before the PIN does not build the
 * database; a read then fails with the key gate's refusal rather than finding no DID.
 */
@Singleton
class MediatorDidRepositoryImpl @Inject constructor(
    private val accountDao: Lazy<AccountDao>,
    private val naviaManager: NaviaManager,
) : MediatorDidRepository {
    companion object {
        private const val TAG = "MediatorDidRepository"
    }

    // The dial loop and the invite link both ask first, so two DIDs would otherwise be minted
    private val mintLock = Mutex()

    override suspend fun getOwnMediatorDid(): String? = accountDao.get().get()?.mediatorDid

    override suspend fun getOrCreateOwnMediatorDid(): String? {
        getOwnMediatorDid()?.let { return it }
        return mintLock.withLock {
            getOwnMediatorDid() ?: mint()
        }
    }

    // A failed save still returns the DID, so the dial connects with it as it always did
    private suspend fun mint(): String? {
        val did = try {
            naviaManager.generateDid(DidCommTypes.AUTH, emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: Navia's text can quote a DID
            Logger.e(TAG, "Error generating DID: ${e.javaClass.simpleName}")
            return null
        }
        try {
            accountDao.get().setMediatorDid(did)
            Logger.d(TAG, "Generated new DID for mediator")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The session closed since the read: the dial must not go on with a DID that is not stored
            if (e.isLockRefusal()) throw e
            Logger.e(TAG, "Error saving DID: ${e.javaClass.simpleName}")
        }
        return did
    }
}
