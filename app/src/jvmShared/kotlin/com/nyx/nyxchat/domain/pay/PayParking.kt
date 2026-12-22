package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Where the chats that wait for a token are kept across a restart. */
interface ParkedStore {
    suspend fun load(): Set<String>

    suspend fun save(did: String, parked: Boolean)

    companion object {
        /** Keeps nothing: a build or a test without the wallet. */
        val None = object : ParkedStore {
            override suspend fun load(): Set<String> = emptySet()

            override suspend fun save(did: String, parked: Boolean) = Unit
        }
    }
}

/**
 * The DIDs a send could not fund for want of a token, and what wakes the outbox for them. A chat
 * waits for its peer to write (which funds this side's DID), and its notice is kept in the wallet
 * ([ParkedStore]) so it stands after a restart; a group waits for any inbound group frame, and
 * nothing of it is stored: the outbox's own replay finds the same refusal again.
 */
@Singleton
class PayParking(private val store: ParkedStore = ParkedStore.None) {

    @Inject
    constructor(wallet: dagger.Lazy<PayWallet>) : this(
        object : ParkedStore {
            override suspend fun load() = wallet.get().parkedChats()

            override suspend fun save(did: String, parked: Boolean) = wallet.get().setParked(did, parked)
        },
    )

    private val parkedChats = MutableStateFlow<Set<String>>(emptySet())
    private val parkedGroupDids = MutableStateFlow<Set<String>>(emptySet())
    private val retryRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Volatile
    private var loaded = false

    /** The peers of chats whose last send found nobody to pay for it: the chat shows its notice. */
    val needsSubscription: StateFlow<Set<String>> = parkedChats.asStateFlow()

    /** Emits when parked sends may go through now. */
    val retries: SharedFlow<Unit> = retryRequests.asSharedFlow()

    /** Reads the notices kept before the last restart; the engine calls it when a session opens. */
    suspend fun restore() {
        if (loaded) return
        val saved = store.load()
        parkedChats.update { it + saved }
        loaded = true
    }

    suspend fun park(did: String, group: Boolean) {
        if (group) {
            parkedGroupDids.update { it + did }
            return
        }
        restore()
        parkedChats.update { it + did }
        store.save(did, true)
    }

    /** [dids] were funded: nothing waits for them any more. */
    suspend fun funded(dids: Collection<String>) {
        restore()
        dids.filter { it in parkedChats.value }.forEach { did ->
            parkedChats.update { it - did }
            store.save(did, false)
        }
    }

    /** A frame from [peerDid] arrived: it funded this side's DID, so a parked send to it may go. */
    suspend fun inboundFrom(peerDid: String) {
        restore()
        if (peerDid !in parkedChats.value) return
        parkedChats.update { it - peerDid }
        store.save(peerDid, false)
        retryRequests.tryEmit(Unit)
    }

    /** Tokens came into the wallet from another device of the account: every parked send may go again. */
    suspend fun tokensArrived() {
        restore()
        if (parkedChats.value.isEmpty() && parkedGroupDids.value.isEmpty()) return
        parkedGroupDids.value = emptySet()
        retryRequests.tryEmit(Unit)
    }

    fun inboundGroupFrame() {
        if (parkedGroupDids.value.isEmpty()) return
        parkedGroupDids.value = emptySet()
        retryRequests.tryEmit(Unit)
    }
}

/** The peers of chats that wait for the peer to write first, now and on every change. */
class ObserveNeedsSubscriptionUseCase @Inject constructor(private val parking: PayParking) {
    operator fun invoke(): StateFlow<Set<String>> = parking.needsSubscription
}
