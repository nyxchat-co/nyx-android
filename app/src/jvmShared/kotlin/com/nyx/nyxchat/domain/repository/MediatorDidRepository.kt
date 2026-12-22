package com.nyx.nyxchat.domain.repository

/**
 * Owns this device's own DID for the mediator connection: the identity the app authenticates
 * with on the WebSocket and advertises to the mediator.
 */
interface MediatorDidRepository {
    /**
     * Returns the stored mediator DID, or null until one has been generated and saved.
     *
     * The DID is in the encrypted database, so a read throws while the data keys are not open.
     * That is not the same as no DID yet: a caller that generates one on null must not do so then.
     */
    suspend fun getOwnMediatorDid(): String?

    /**
     * Returns the stored mediator DID, minting and saving one first when there is none.
     * Returns null when Navia cannot make one; the next call tries again. Throws, and mints
     * nothing, while the data keys are not open.
     */
    suspend fun getOrCreateOwnMediatorDid(): String?
}
