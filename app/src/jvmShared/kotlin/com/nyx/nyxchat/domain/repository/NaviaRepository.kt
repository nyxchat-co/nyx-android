package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.model.RoutedFrame

/**
 * Repository interface for Navia DIDComm operations.
 *
 * This interface defines the contract for DIDComm (Decentralized Identifier Communication)
 * operations using the Navia Rust library. It provides functionality for:
 * - DID generation and management
 * - Message encryption/decryption using DIDComm protocols
 * - Secure key-value storage in encrypted database
 *
 * All operations are asynchronous and return [Result] for proper error handling.
 *
 * @see <a href="https://identity.foundation/didcomm-messaging/spec/">DIDComm Messaging Specification</a>
 */
interface NaviaRepository {
    /**
     * Generates a new Decentralized Identifier (DID) for the current user.
     *
     * @param serviceEndpoint The URI where this DID can be reached for communication
     * @param routingKeys Optional list of routing keys for message forwarding
     * @return [Result] containing the generated DID string or an error
     */
    suspend fun generateDID(
        serviceEndpoint: String,
        routingKeys: List<String> = emptyList(),
    ): Result<String>

    /**
     * Generates a DID for a whistle account: like [generateDID], and recorded as a whistle account
     * before it is returned, so the main socket's pack functions refuse it from then on and only
     * the whistle link can speak as it.
     *
     * @return [Result] containing the DID, or an error when it could not be made or recorded
     */
    suspend fun generateWhistleDID(
        serviceEndpoint: String,
        routingKeys: List<String> = emptyList(),
    ): Result<String>

    /**
     * Members joined the group whose DID of ours is [ourGroupDid]: for each whose group DID is
     * greater than ours, asks it for an Olm session (the smaller group DID of a pair makes the
     * first move, so the two never both start one), then applies the `init`s that arrived from
     * members the roster had not listed yet. Best effort: it never throws.
     */
    suspend fun ratchetPeersAdded(ourGroupDid: String, memberDids: List<String>)

    /** The members [memberDids] of [ourGroupDid]'s group are gone: their sessions and pinned keys go. Never throws. */
    suspend fun ratchetPeersRemoved(ourGroupDid: String, memberDids: List<String>)

    /**
     * Mints a one-time key for the pairwise Olm ratchet and returns it with the identity key as the
     * bundle a peer starts a session from: the `rk` of an invite QR, a group invite or a whistle
     * accept. The account of [did] is created if it has none.
     */
    suspend fun mintRatchetBundle(did: String): Result<PeerBundle>

    /**
     * Starts the outbound Olm session from [ourDid] to [peerDid] out of the peer's [bundle], and pins
     * its identity key: the next message to the peer is the pre-key message. Taking the same bundle
     * again keeps the session it made.
     */
    suspend fun startRatchetSession(ourDid: String, peerDid: String, bundle: PeerBundle): Result<Unit>

    /**
     * Moves the ratchet pair of [ourDid] from [oldPeerDid] to [newPeerDid] in one step: the old
     * peer's sessions and record are dropped, and an outbound session to the new one is started from
     * its [bundle], with the first frame and a resend owed. All of it or none of it; taking the same
     * rebind again changes nothing.
     *
     * [alongside] runs in the same database transaction, after the pair moved, and what it throws undoes
     * the move. The new session is announced to the flush only once that transaction has committed.
     */
    suspend fun rebindRatchetPeer(ourDid: String, oldPeerDid: String, newPeerDid: String, bundle: PeerBundle, alongside: suspend () -> Unit): Result<Unit>

    /** Owes [peerDid] a resend of what [ourDid] sent it and no delivery came for. */
    suspend fun oweRatchetResend(ourDid: String, peerDid: String)

    /**
     * Packs [message] for the peer [recipientDID] as a sealed-sender frame for the peer's mediator.
     *
     * The message is authcrypted from [senderDID] to the recipient, that frame is anoncrypted to the
     * recipient again, and the result travels as the attachment of a forward anoncrypted to the
     * mediator the recipient's DID document names. The mediator finds no sender in it, and nothing
     * is signed.
     *
     * @param message The plaintext message to encrypt
     * @param senderDID The DID of the sender
     * @param recipientDID The DID of the recipient, not the mediator's
     * @return [Result] containing the frame and the id its ACK or NACK names, or an error. A
     *   recipient whose mediator is not this build's mediator is an error.
     */
    suspend fun packRouted(
        message: String,
        senderDID: String,
        recipientDID: String,
    ): Result<RoutedFrame>

    /**
     * Stores data in the encrypted Navia database.
     *
     * Data is organized by category and key for efficient retrieval.
     * All data is encrypted at rest.
     *
     * @param category The category/namespace for the data
     * @param key The unique key within the category
     * @param value The value to store
     * @return [Result] indicating success or failure
     */
    suspend fun storeSecureData(
        category: String,
        key: String,
        value: String,
    ): Result<Unit>

    /**
     * Retrieves data from the encrypted Navia database.
     *
     * @param category The category/namespace of the data
     * @param key The unique key within the category
     * @return [Result] containing the retrieved value or an error
     */
    suspend fun getSecureData(
        category: String,
        key: String,
    ): Result<String?>

    /**
     * Updates existing data in the encrypted Navia database.
     *
     * @param category The category/namespace of the data
     * @param key The unique key within the category
     * @param value The new value to store
     * @return [Result] indicating success or failure
     */
    suspend fun updateSecureData(
        category: String,
        key: String,
        value: String,
    ): Result<Unit>

    /**
     * Removes data from the encrypted Navia database.
     *
     * @param category The category/namespace of the data
     * @param key The unique key within the category
     * @return [Result] indicating success or failure
     */
    suspend fun removeSecureData(
        category: String,
        key: String,
    ): Result<Unit>

    /**
     * Opens the Navia database and prepares the DIDComm interface.
     *
     * Idempotent: calls after a successful initialization return immediately. Every other
     * operation initializes lazily on first use, so call this as an eager warm-up once the
     * user is authenticated.
     *
     * @throws RuntimeException wrapping the DidComm or native-library failure when
     *   initialization fails. Callers catch it and map it to their own error state.
     */
    suspend fun initialize()

    /**
     * Checks if the Navia service is initialized and ready.
     *
     * @return true if Navia is initialized, false otherwise
     */
    suspend fun isInitialized(): Boolean

    /**
     * Closes the Navia connection and releases resources.
     *
     * Should be called when the service is no longer needed to ensure
     * proper cleanup of native resources.
     */
    suspend fun close()
}
