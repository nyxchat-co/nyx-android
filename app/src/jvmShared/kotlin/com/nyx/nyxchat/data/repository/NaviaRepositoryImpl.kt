package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.navia.ForeignMediatorException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.RatchetCryptoException
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.NaviaStoreException
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.sqliteCode
import kotlinx.coroutines.CancellationException
import uniffi.navia_core.DidCommException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of [NaviaRepository] using the Navia Rust library.
 *
 * This implementation handles all DIDComm operations and secure storage
 * through the [NaviaManager], providing proper error mapping and result
 * transformation for the domain layer.
 *
 * All operations are executed asynchronously and errors are properly
 * mapped to domain-specific [AppError] types. Each [AppError] names the failure's type, never its
 * message and never with the failure as its cause: Navia's text can quote DIDs, and callers log
 * these errors. A [CancellationException] is rethrown as it is:
 * mapped into a [Result.Error], it would turn a cancelled caller into a failed one and let the
 * cancelled coroutine carry on as if it were still wanted.
 *
 * @property naviaManager The manager handling Navia operations
 */
@Singleton
class NaviaRepositoryImpl
@Inject
constructor(
    private val naviaManager: NaviaManager,
    private val receiveDids: dagger.Lazy<ReceiveDidFactory>,
) : NaviaRepository {
    override suspend fun generateDID(
        serviceEndpoint: String,
        routingKeys: List<String>,
    ): Result<String> = try {
        Result.Success(receiveDids.get().create(serviceEndpoint, routingKeys))
    } catch (e: DidCommException) {
        Result.Error(mapNaviaError(e))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.GeneralError("Failed to generate DID: ${e.javaClass.simpleName}"))
    }

    override suspend fun generateWhistleDID(
        serviceEndpoint: String,
        routingKeys: List<String>,
    ): Result<String> = try {
        Result.Success(naviaManager.generateWhistleDid(serviceEndpoint, routingKeys))
    } catch (e: DidCommException) {
        Result.Error(mapNaviaError(e))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.GeneralError("Failed to generate a whistle DID: ${e.javaClass.simpleName}"))
    }

    override suspend fun packRouted(
        message: String,
        senderDID: String,
        recipientDID: String,
    ): Result<RoutedFrame> = try {
        val packed = naviaManager.packRouted(message, senderDID, recipientDID)
        Result.Success(packed)
    } catch (e: DidCommException) {
        Result.Error(mapNaviaError(e))
    } catch (e: ForeignMediatorException) {
        Result.Error(AppError.ValidationError("Recipient names another mediator"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.GeneralError("Failed to pack message: ${e.javaClass.simpleName}"))
    }

    override suspend fun mintRatchetBundle(did: String): Result<PeerBundle> = try {
        Result.Success(naviaManager.mintRatchetBundle(did))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.GeneralError("Failed to mint a ratchet bundle: ${e.javaClass.simpleName}"))
    }

    override suspend fun ratchetPeersAdded(ourGroupDid: String, memberDids: List<String>) {
        try {
            naviaManager.ratchetPeersAdded(ourGroupDid, memberDids)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("NaviaRepository", "Group sessions were not started: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun ratchetPeersRemoved(ourGroupDid: String, memberDids: List<String>) {
        try {
            naviaManager.ratchetPeersRemoved(ourGroupDid, memberDids)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("NaviaRepository", "Group sessions were not dropped: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun startRatchetSession(ourDid: String, peerDid: String, bundle: PeerBundle): Result<Unit> = try {
        naviaManager.startRatchetSession(ourDid, peerDid, bundle)
        Result.Success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RatchetCryptoException) {
        // The engine's refusal of the bundle itself is final; any other failure may pass
        Result.Error(if (e.refusesBundle()) AppError.ValidationError("The ratchet bundle was refused") else AppError.GeneralError("Failed to start a ratchet session: ${e.javaClass.simpleName}"))
    } catch (e: Exception) {
        if (e.isStoreFailure()) throw e
        Result.Error(AppError.GeneralError("Failed to start a ratchet session: ${e.javaClass.simpleName}"))
    }

    override suspend fun oweRatchetResend(ourDid: String, peerDid: String) = naviaManager.oweRatchetResend(ourDid, peerDid)

    override suspend fun rebindRatchetPeer(ourDid: String, oldPeerDid: String, newPeerDid: String, bundle: PeerBundle, alongside: suspend () -> Unit): Result<Unit> = try {
        naviaManager.rebindRatchetPeer(ourDid, oldPeerDid, newPeerDid, bundle, alongside)
        Result.Success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RatchetCryptoException) {
        Result.Error(if (e.refusesBundle()) AppError.ValidationError("The ratchet bundle was refused") else AppError.GeneralError("Failed to move a ratchet session: ${e.javaClass.simpleName}"))
    } catch (e: Exception) {
        if (e.isStoreFailure()) throw e
        Result.Error(AppError.GeneralError("Failed to move a ratchet session: ${e.javaClass.simpleName}"))
    }

    override suspend fun storeSecureData(
        category: String,
        key: String,
        value: String,
    ): Result<Unit> = try {
        naviaManager.insert(category, key, value)
        Result.Success(Unit)
    } catch (e: DidCommException) {
        Result.Error(mapNaviaError(e))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.DatabaseError("Failed to store data: ${e.javaClass.simpleName}"))
    }

    override suspend fun getSecureData(
        category: String,
        key: String,
    ): Result<String?> = try {
        val value = naviaManager.get(category, key)
        Result.Success(value)
    } catch (e: DidCommException) {
        // Handle not found case gracefully
        if (e.message?.contains("not found", ignoreCase = true) == true) {
            Result.Success(null)
        } else {
            Result.Error(mapNaviaError(e))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.DatabaseError("Failed to retrieve data: ${e.javaClass.simpleName}"))
    }

    override suspend fun updateSecureData(
        category: String,
        key: String,
        value: String,
    ): Result<Unit> = try {
        naviaManager.update(category, key, value)
        Result.Success(Unit)
    } catch (e: DidCommException) {
        Result.Error(mapNaviaError(e))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.DatabaseError("Failed to update data: ${e.javaClass.simpleName}"))
    }

    override suspend fun removeSecureData(
        category: String,
        key: String,
    ): Result<Unit> = try {
        naviaManager.remove(category, key)
        Result.Success(Unit)
    } catch (e: DidCommException) {
        Result.Error(mapNaviaError(e))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(AppError.DatabaseError("Failed to remove data: ${e.javaClass.simpleName}"))
    }

    /**
     * Delegates straight to [NaviaManager.initialize], which already wraps every failure in a
     * [RuntimeException]; the exception propagates unchanged so the caller owns the error state.
     */
    override suspend fun initialize() {
        naviaManager.initialize()
    }

    override suspend fun isInitialized(): Boolean = naviaManager.isInitialized()

    override suspend fun close() {
        naviaManager.close()
    }

    /**
     * Maps Navia-specific exceptions to domain [AppError] types, by the exception's type only. A failure of the store keeps
     * SQLite's code as well, by which a busy or full store is told from one that will fail again.
     *
     * @param e The DidCommException to map
     * @return An appropriate AppError for the domain layer
     */
    private fun mapNaviaError(e: DidCommException): AppError = when (e) {
        is DidCommException.DatabaseException ->
            AppError.DatabaseError("Navia database error: ${e.javaClass.simpleName}", e.sqliteCode()?.let(::NaviaStoreException))
        is DidCommException.ParsingException ->
            AppError.ValidationError("Invalid data format: ${e.javaClass.simpleName}")
        is DidCommException.DidGenerationException ->
            AppError.CryptoError("DID generation failed: ${e.javaClass.simpleName}")
        is DidCommException.PackingException ->
            AppError.CryptoError("Message encryption failed: ${e.javaClass.simpleName}")
        is DidCommException.UnpackingException,
        is DidCommException.SenderNotProven,
        is DidCommException.Expired,
        is DidCommException.NotYetValid,
        ->
            AppError.CryptoError("Message decryption failed: ${e.javaClass.simpleName}")
        is DidCommException.NotRoutable ->
            AppError.ValidationError("Recipient is not routable: ${e.javaClass.simpleName}")
        is DidCommException.ValidationException ->
            AppError.ValidationError("Validation failed: ${e.javaClass.simpleName}")
        is DidCommException.GeneralException ->
            AppError.GeneralError("Navia operation failed: ${e.javaClass.simpleName}")
    }
}
