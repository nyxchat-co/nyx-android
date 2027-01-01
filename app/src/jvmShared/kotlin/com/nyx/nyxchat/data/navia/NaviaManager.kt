/**
 * Navia Integration - DIDComm Implementation for Nyx Kotlin
 *
 * This package contains the integration with Navia, a Rust-based library that provides
 * DIDComm (Decentralized Identifier Communication) functionality. The integration uses
 * UniFFI (Universal Foreign Function Interface) to generate Kotlin bindings from Rust code.
 *
 * Architecture Overview:
 * - Rust Library: Core DIDComm implementation in Rust (located at /navia)
 * - UniFFI Bindings: Auto-generated Kotlin code from Rust definitions
 * - Integration Layer: This package provides clean architecture integration
 *
 * Key Components:
 * - NaviaManager: Manages the Rust library lifecycle and operations
 * - NaviaRepository: Domain interface for DIDComm operations
 * - NaviaRepositoryImpl: Repository implementation with error mapping
 *
 * Security:
 * - Database encrypted with the seed the key vault holds
 * - Per-installation unique encryption keys
 * - End-to-end message encryption using DIDComm protocols
 *
 * For detailed documentation, see ARCHITECTURE.md in the project root.
 */
package com.nyx.nyxchat.data.navia

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.DiagNaviaOp
import com.nyx.nyxchat.data.diag.naviaErr
import com.nyx.nyxchat.data.directory.MediatorOrigin
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.ratchet.RatchetSealer
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.data.whistle.PeerDirectPacked
import com.nyx.nyxchat.data.whistle.WhistlePacked
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.crypto.Argon2Params
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import uniffi.navia_core.DidComInterface
import uniffi.navia_core.DidCommException
import uniffi.navia_core.DidCommMessage
import uniffi.navia_core.KeyValue
import uniffi.navia_core.PackedFrame
import uniffi.navia_core.RawEntry
import uniffi.navia_core.UnpackedMessage
import uniffi.navia_core.VerifiedDeviceList
import uniffi.navia_core.deriveKeyArgon2id
import java.io.File
import java.nio.CharBuffer
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * Manages Navia DIDComm operations and secure storage.
 *
 * This class provides a bridge between the Kotlin application and the Rust-based
 * Navia library for DIDComm operations. It handles:
 * - Initialization of the Navia database with secure seed generation
 * - DID (Decentralized Identifier) generation and management
 * - Message encryption/decryption using DIDComm protocols
 * - Secure key-value storage in an encrypted database
 *
 * The Navia database is stored in the app's private storage and encrypted using
 * the 32-byte seed the key vault holds, read from the [KeyGate] at each open.
 *
 * Threading: every public suspend function runs its whole body on [ioDispatcher], so callers
 * may call from any dispatcher, Main included. The UniFFI bindings are `suspend` and hand the
 * async Rust work to Navia's own tokio runtime, but what runs on the calling thread is still
 * heavy: the `DidComInterface` constructor (native library load and a multi-thread runtime),
 * the seed read from the [KeyGate], the synchronous start of every call
 * (validation, conversions, store-key encoding) and `destroy()`, which waits for the runtime's
 * threads. A first call from a ViewModel went through all of that on Main via
 * [ensureInitialized]; measured elapsed times under load were 2.7–4.9 s for generateDid,
 * 0.6–1.2 s for pack and 2.3 s for a secure-store read or write, and the app ended in an
 * "Input dispatching timed out" ANR. Initialization is serialized by a mutex.
 *
 * Errors: a [DidCommException] from an operation reaches the caller as its own type, which
 * `NaviaRepositoryImpl` maps. A failed [initialize] throws a [RuntimeException] that wraps the
 * cause, except a refusal of the [KeyGate], which reaches the caller as its own
 * [KeyGateClosedException]. A [CancellationException] from any call is rethrown as it is.
 *
 * Lifecycle: the operations come in two kinds.
 * - The lazy operations ([generateDid], [packRouted], [packDirect], [insert], [get],
 *   [update], [remove], [insertBatch], [getBatch]) open Navia on demand through
 *   [ensureInitialized], opening the store with the seed the key gate holds. They serve
 *   the callers that run while the user is signed in: the websocket dial (the AUTH frame and the
 *   mediator-facing DID), the repositories and the message handlers. The open passes the
 *   [KeyGate] only between a PIN and the session close, so a lazy operation on a closed Navia
 *   outside that span throws [KeyGateClosedException] instead of reopening it; on an open Navia it
 *   runs until the session close shuts Navia.
 * - The `IfOpen` operations ([packRoutedIfOpen], [packDirectIfOpen], [unpackIfOpen], [getIfOpen],
 *   [insertIfOpen], [updateIfOpen], [removeIfOpen]) serve the socket and background paths that
 *   must never reopen Navia behind the app lock: the decode stage's unpack and store probe, the
 *   delivery ACK, the liveness probe, the `delivered` receipt a message handler sends from the
 *   dispatch stage and the resume of unconfirmed invite accepts. Each one calls the Navia that is
 *   open when it starts and throws [NaviaClosedException] when there is none, or when the call
 *   reaches an interface that [close] has begun to destroy. A call already inside Navia when
 *   [close] destroys it finishes normally. They never initialise.
 *
 * Whistle accounts: a whistle DID is recorded in the [WHISTLE_ACCOUNTS] registry when it is made
 * ([generateWhistleDid]), before it is returned. The five pack variants of the main socket
 * ([packRouted], [packRoutedIfOpen], [packDirect], [packDirectIfOpen], [packSelfProbeIfOpen])
 * refuse a `from` that is in the registry with a [WhistleDidOnMainSocketException], before the
 * ratchet seals anything, and a failed registry read refuses too. A whistle frame is packed by
 * [packWhistleRouted], [packWhistleRoutedIfOpen], [packWhistleDirect] or [packWhistleDirectIfOpen]
 * only, which hand back a [WhistlePacked] that no main-socket send accepts.
 *
 * Mailbox accounts (`docs/protocols/mailboxes.md`) are the same in kind: [generateMailboxDid]
 * records the DID in [MAILBOX_ACCOUNTS] first, and both guards ([isOffMainDid]) treat a mailbox DID
 * like a whistle DID. The difference is the registry's fate in a backup, which carries it.
 *
 * @property dirs Where the Navia database file lives
 * @property ioDispatcher Where every call into Navia runs; `Dispatchers.IO` in
 *   production, a test dispatcher in unit tests
 * @property keyGate Checked before every open ([initialize]): Navia opens only between a PIN and
 *   the session close
 * @property mediatorOrigin The origin of the mediator this build talks to. A routed pack is
 *   handed back only when the recipient's DID document names that origin ([packRouted]).
 * @property ratchet The ratchet layer every peer pack goes through ([packRouted],
 *   [packRoutedIfOpen]): the message is encrypted on the pair's Olm session, and the session blob
 *   is committed, before Navia packs the frame. Only the types of
 *   [com.nyx.nyxchat.data.ratchet.RatchetWire.BARE_SEND_TYPES] leave without it. A pack for a pair
 *   with no session throws [com.nyx.nyxchat.data.ratchet.RatchetNoSessionException]: the caller
 *   keeps the message queued.
 */
/** The one type [NaviaManager.packSelfProbeIfOpen] packs. */
private const val SELF_PROBE_TYPE = "https://didcomm.org/trust-ping/2.0/ping"

@Singleton
class NaviaManager internal constructor(
    private val dirs: AppDirs,
    private val ioDispatcher: CoroutineDispatcher,
    private val keyGate: KeyGate,
    private val mediatorOrigin: MediatorOriginConfig,
    /**
     * Wraps every peer pack in the ratchet; null packs a peer message bare, which only a test does.
     * Resolved on first use: the sealer reads the device table, and the app builds this manager
     * at process start, before the PIN opens the database.
     */
    ratchetLayer: dagger.Lazy<RatchetSealer>? = null,
) {
    private val ratchet: RatchetSealer? by lazy { ratchetLayer?.get() }

    @Inject
    constructor(
        dirs: AppDirs,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        keyGate: KeyGate,
        mediatorOrigin: MediatorOriginConfig,
        ratchet: javax.inject.Provider<RatchetSealer>,
    ) : this(dirs, ioDispatcher, keyGate, mediatorOrigin, dagger.Lazy { ratchet.get() })

    companion object {
        private const val TAG = "NaviaManager"

        // Categories for organized storage
        object Categories {
            const val CONTACTS = "contacts"
            const val MESSAGES = "messages"
            const val SETTINGS = "settings"
        }

        /**
         * The store category the messaging library keeps every private key in, under the key's id
         * (`CATEGORY_SECRET`, navia 1.5.0).
         */
        private const val SECRET_CATEGORY = "secret"

        /**
         * The ids [generateDid] gives a new DID's two private keys, after the DID and `#`: the
         * Ed25519 signing key first, then the X25519 key agreement key (the messaging
         * library `generate_did`).
         */
        private val GENERATED_KEY_FRAGMENTS = listOf("key-1", "key-2")

        /** How Askar words the removal of an entry it does not hold, as navia's error message carries it. */
        private const val ENTRY_NOT_FOUND = "not found"

        /**
         * The store category of the whistle registry: one entry per whistle account, keyed by
         * [whistleAccountKey] of the whistle DID, with the value `{"did": <DID>, "established": <bool>}`
         * ([isWhistleDid], [setWhistleEstablished]). The entries never leave the device: a backup
         * carries neither this category nor a key of a DID listed here.
         */
        const val WHISTLE_ACCOUNTS = "whistle_accounts"

        /**
         * The store category of the mailbox registry: one entry per mailbox account, keyed by
         * [whistleAccountKey] of the mailbox DID, with the value `{"did": <DID>}`. Unlike the whistle
         * registry it is carried by a backup, with the mailbox's keys.
         */
        const val MAILBOX_ACCOUNTS = "mailbox_accounts"

        const val FIELD_DID = "did"
        private const val FIELD_ESTABLISHED = "established"

        /**
         * The storage key of what is kept under [did]: its SHA-256 as lowercase hex, 64 characters.
         * Navia accepts a storage key of at most 255 characters made of letters, digits, `-` and `_`
         * only, and a DID is neither (it holds `:` and a did:peer:2 is longer than 255).
         */
        fun storageKey(did: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(did.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** The [storageKey] of the registry entry of [did]. */
        fun whistleAccountKey(did: String): String = storageKey(did)
    }

    // Written under initMutex, but read without it by every operation. The operations run on a
    // multi-threaded dispatcher, so the writes must be visible to them.
    @Volatile
    private var naviaInterface: DidComInterface? = null
    private val initMutex = Mutex()

    @Volatile
    private var isInitialized = false

    /**
     * What the registry says of each DID asked about, positive and negative. A DID becomes a whistle
     * DID only in [generateWhistleDid], which writes the record first, so a negative entry cannot
     * go stale for a DID that exists already. Cleared by [close].
     */
    private val whistleVerdicts = ConcurrentHashMap<String, Boolean>()

    /** [whistleVerdicts] for the [MAILBOX_ACCOUNTS] registry, which [generateMailboxDid] alone writes. */
    private val mailboxVerdicts = ConcurrentHashMap<String, Boolean>()

    /**
     * Initializes the Navia interface if not already initialized.
     *
     * This method is thread-safe and will only initialize once.
     * Subsequent calls will return immediately if already initialized.
     * Constructing the interface loads the native library and opening the database goes through
     * Askar. Both block, so both run on [ioDispatcher].
     * The seed copy is zeroed once open() returns or throws. An attempt that fails or is
     * cancelled destroys the interface it created, so no native runtime outlives it.
     *
     * A closed Navia opens only while the [KeyGate] is open, from a PIN until the session closes.
     * The gate is checked under the mutex, before the interface is constructed. A session close
     * that lands after that check is caught by the seed read's own check, which fails the
     * attempt like any other failure: the interface is destroyed and Navia stays closed.
     *
     * @throws KeyGateClosedException when Navia is closed and the key gate is closed; never wrapped
     * @throws RuntimeException if initialization fails; its message names the failure's type
     *   only, and the failure is not attached as its cause
     * @throws CancellationException if the caller is cancelled (while waiting for the mutex, while
     *   `open` is parked or when the dispatcher hop returns); never wrapped
     */
    suspend fun initialize() {
        withContext(ioDispatcher) {
            initMutex.withLock {
                initializeLocked()
            }
        }
    }

    /** The body of [initialize]. The caller holds [initMutex] and is already on [ioDispatcher]. */
    private suspend fun initializeLocked() {
        if (isInitialized) {
            Logger.d(TAG, "Navia already initialized")
            return
        }

        // Outside the try below, so the refusal reaches the caller as it is.
        keyGate.requireOpen(KeyGate.Site.NAVIA_OPEN)

        // Every DidComInterface owns a tokio runtime and its worker threads. Until it is published
        // below, this local owns the instance, and the finally destroys it on every way out:
        // a failed seed derivation, a failed open, a caller cancelled while open() is parked.
        var unpublished: DidComInterface? = null
        try {
            val dbFile = File(dirs.files, AppConstants.Database.NAVIA_FILE)
            val dbPath = dbFile.absolutePath

            Logger.d(TAG, "Initializing Navia database")

            val didCommInterface = DidComInterface(dbPath)
            unpublished = didCommInterface

            // The seed is the key material Askar derives the store key from. UniFFI copies it
            // into a native buffer the moment open() is called, so this array is wiped however
            // open() ends: success, failure or cancellation.
            val seed = keyGate.naviaSeed()
            try {
                didCommInterface.open(dbPath, seed)
            } finally {
                seed.fill(0)
            }

            naviaInterface = didCommInterface
            unpublished = null
            isInitialized = true

            Logger.d(TAG, "Navia initialized successfully")
        } catch (e: CancellationException) {
            // Cancellation is not an initialization failure. Wrapped in a RuntimeException it
            // would turn a cancelled caller into a failed one.
            throw e
        } catch (e: DidCommException) {
            // By type only, and without Navia's error as the cause: its text can quote DIDs, and
            // a debug build prints a cause chain unsanitised
            Logger.e(TAG, "Failed to initialize Navia: ${e.javaClass.simpleName}")
            DiagLog.event(DiagCode.NAVIA_ERR, DiagKey.OP to DiagNaviaOp.INIT, DiagKey.ERR to naviaErr(e))
            throw RuntimeException("Failed to initialize Navia: ${e.javaClass.simpleName}")
        } catch (e: UnsatisfiedLinkError) {
            Logger.e(TAG, "Failed to load native library: ${e.javaClass.simpleName}. Please ensure JNA is properly configured.")
            DiagLog.event(DiagCode.NAVIA_ERR, DiagKey.OP to DiagNaviaOp.INIT, DiagKey.ERR to 0)
            throw RuntimeException("Native library loading failed. This is likely a build configuration issue.", e)
        } catch (e: Exception) {
            // As above: a UniFFI internal error carries Navia's text too
            Logger.e(TAG, "Unexpected error initializing Navia: ${e.javaClass.simpleName}")
            throw RuntimeException("Failed to initialize Navia: ${e.javaClass.simpleName}")
        } finally {
            unpublished?.let(::destroyUnpublished)
        }
    }

    /**
     * Destroys an interface [initializeLocked] created but never published. It runs while an
     * exception is already on its way out, so a failing destroy is logged and never replaces it.
     */
    private fun destroyUnpublished(didCommInterface: DidComInterface) {
        try {
            didCommInterface.destroy()
        } catch (e: Exception) {
            Logger.e(TAG, "Error destroying a Navia interface that did not open: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Ensures Navia is initialized before performing operations.
     *
     * @throws KeyGateClosedException when Navia is closed and the key gate is closed
     * @throws RuntimeException if initialization fails
     */
    private suspend fun ensureInitialized() {
        if (!isInitialized) {
            initialize()
        }
    }

    /**
     * Gets the Navia interface, ensuring it's initialized.
     *
     * @return The initialized DidComInterface
     * @throws IllegalStateException if interface is null after initialization
     */
    private suspend fun getInterface(): DidComInterface {
        ensureInitialized()
        return naviaInterface ?: throw IllegalStateException("Navia interface is null after initialization")
    }

    /**
     * Generates a new DID (Decentralized Identifier).
     *
     * @param uri The service endpoint URI for the DID
     * @param routingKeys Optional routing keys for message forwarding
     * @return The generated DID string
     * @throws DidCommException if generation fails
     */
    suspend fun generateDid(
        uri: String,
        routingKeys: List<String> = emptyList(),
    ): String = withContext(ioDispatcher) {
        // Neither the service-endpoint URI nor the resulting DID is logged: both are
        // mediator/identity material that would link this install to a routing endpoint.
        Logger.d(TAG, "Generating DID")
        val did = getInterface().generateDid(uri, routingKeys)
        Logger.d(TAG, "DID generated successfully")
        did
    }

    /**
     * Generates a DID like [generateDid] and records it as a whistle account before it is handed
     * back. Only a DID made here is a whistle DID ([isWhistleDid]); when the record cannot be
     * written the exception reaches the caller and the DID is never used.
     *
     * @throws DidCommException if generation or the registry write fails
     */
    suspend fun generateWhistleDid(
        uri: String,
        routingKeys: List<String> = emptyList(),
    ): String = withContext(ioDispatcher) {
        Logger.d(TAG, "Generating a whistle DID")
        val navia = getInterface()
        val did = navia.generateDid(uri, routingKeys)
        navia.insert(WHISTLE_ACCOUNTS, whistleAccountKey(did), whistleRecord(did, established = false))
        whistleVerdicts[did] = true
        did
    }

    /**
     * Whether [did] is a whistle DID, opening Navia first when it is closed. Navia answers a missing
     * entry with an empty value, which reads as "no"; a store read that fails throws, so an
     * unreadable registry never reads as "not a whistle".
     *
     * @throws DidCommException if the registry cannot be read
     */
    suspend fun isWhistleDid(did: String): Boolean = withContext(ioDispatcher) {
        whistleVerdicts[did] ?: readVerdict(whistleVerdicts, did) { getInterface().get(WHISTLE_ACCOUNTS, whistleAccountKey(did)) }
    }

    /**
     * [isWhistleDid] on the Navia that is open right now; it never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException if the registry cannot be read
     */
    suspend fun isWhistleDidIfOpen(did: String): Boolean = withContext(ioDispatcher) {
        whistleVerdicts[did] ?: readVerdict(whistleVerdicts, did) { onOpenInterface { navia -> navia.get(WHISTLE_ACCOUNTS, whistleAccountKey(did)) } }
    }

    /**
     * Generates a DID like [generateDid] and records it as a mailbox account before it is handed
     * back, as [generateWhistleDid] does for a whistle. Only a DID made here is a mailbox DID.
     *
     * @throws DidCommException if generation or the registry write fails
     */
    suspend fun generateMailboxDid(
        uri: String,
        routingKeys: List<String> = emptyList(),
    ): String = withContext(ioDispatcher) {
        Logger.d(TAG, "Generating a mailbox DID")
        val navia = getInterface()
        val did = navia.generateDid(uri, routingKeys)
        navia.insert(MAILBOX_ACCOUNTS, whistleAccountKey(did), accountRecord(did))
        mailboxVerdicts[did] = true
        did
    }

    /** [isWhistleDid] for the mailbox registry: opens Navia first when it is closed. */
    suspend fun isMailboxDid(did: String): Boolean = withContext(ioDispatcher) {
        mailboxVerdicts[did] ?: readVerdict(mailboxVerdicts, did) { getInterface().get(MAILBOX_ACCOUNTS, whistleAccountKey(did)) }
    }

    /** [isMailboxDid] on the Navia that is open right now; it never opens Navia. */
    suspend fun isMailboxDidIfOpen(did: String): Boolean = withContext(ioDispatcher) {
        mailboxVerdicts[did] ?: readVerdict(mailboxVerdicts, did) { onOpenInterface { navia -> navia.get(MAILBOX_ACCOUNTS, whistleAccountKey(did)) } }
    }

    /**
     * The 32-byte token that rings [peerDid] from [ownDid] (`docs/protocols/calls.md`, "Mediator control plane"). Never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException when [peerDid] has no X25519 key or its key is of low order
     */
    suspend fun callTokenIfOpen(ownDid: String, peerDid: String): ByteArray = withContext(ioDispatcher) {
        onOpenInterface { navia -> navia.callToken(ownDid, peerDid) }
    }

    /**
     * The 32-byte verifier of the token that rings [ownDid] from [peerDid]: what the mediator is given in place of the token. Never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException when [peerDid] has no X25519 key or its key is of low order
     */
    suspend fun callVerifierIfOpen(ownDid: String, peerDid: String): ByteArray = withContext(ioDispatcher) {
        onOpenInterface { navia -> navia.callVerifier(ownDid, peerDid) }
    }

    /**
     * Checks the signed device list [blob] against the key of [expectedRoot], the root we pinned. Never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException when the list is malformed, names another root or does not verify
     */
    suspend fun verifyDeviceListIfOpen(blob: ByteArray, expectedRoot: String): VerifiedDeviceList = withContext(ioDispatcher) {
        onOpenInterface { navia -> navia.verifyDeviceList(blob, expectedRoot) }
    }

    /**
     * The list of [rootDid] at [version] naming [devices], signed with the root's `#key-1`. Only the device that holds that key can: the main device. Never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException when a DID or key of the list is malformed, there are more than four devices or the root's key is not in storage
     */
    suspend fun signDeviceListIfOpen(rootDid: String, version: Long, devices: List<Pair<String, ByteArray>>): ByteArray = withContext(ioDispatcher) {
        onOpenInterface { navia -> navia.signDeviceList(rootDid, version.toUInt(), devices.map { (did, ik) -> uniffi.navia_core.LinkedDevice(did, ik) }) }
    }

    /**
     * The closing of [did] (protocol 5.15), signed with its `#key-1`. Never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException when [did] is malformed or its key is not in storage
     */
    suspend fun signDidClosingIfOpen(did: String): ByteArray = withContext(ioDispatcher) {
        onOpenInterface { navia -> navia.signDidClosing(did) }
    }

    /**
     * The DID that [blob] closes. Never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException when [blob] is no closing or its signature does not verify
     */
    suspend fun verifyDidClosingIfOpen(blob: ByteArray): String = withContext(ioDispatcher) {
        onOpenInterface { navia -> navia.verifyDidClosing(blob) }
    }

    /** The `dl` tag of the signed list [blob]. Pure: it opens nothing. */
    fun deviceListTag(blob: ByteArray): String = uniffi.navia_core.deviceListTag(blob)

    /** The cached verdict that [did] is a mailbox DID, without a read: false for a DID not asked about yet. */
    fun isKnownMailboxDid(did: String): Boolean = mailboxVerdicts[did] == true

    /** The cached verdict that [did] is a whistle DID, without a read: false for a DID not asked about yet. */
    fun isKnownWhistleDid(did: String): Boolean = whistleVerdicts[did] == true

    /** Whether [did] has its own socket, as a whistle or a mailbox: opens Navia first when it is closed. */
    suspend fun isOffMainDid(did: String): Boolean = isWhistleDid(did) || isMailboxDid(did)

    /** [isOffMainDid] on the Navia that is open right now; it never opens Navia. */
    suspend fun isOffMainDidIfOpen(did: String): Boolean = isWhistleDidIfOpen(did) || isMailboxDidIfOpen(did)

    /** Whether the mediator has accepted the AUTH of whistle account [did] before: it then asks for the lower proof-of-work cost. False for an unknown DID. */
    suspend fun whistleEstablished(did: String): Boolean = withContext(ioDispatcher) {
        val record = onOpenInterface { navia -> navia.get(WHISTLE_ACCOUNTS, whistleAccountKey(did)) }
        if (record.isEmpty()) return@withContext false
        try {
            org.json.JSONObject(record).optBoolean(FIELD_ESTABLISHED, false)
        } catch (e: org.json.JSONException) {
            false
        }
    }

    /**
     * Records that the mediator accepted the AUTH of whistle account [did] ([established] true), or
     * that it asked for the full proof-of-work again (false), on the Navia that is open now.
     *
     * @throws NaviaClosedException when Navia is not open
     * @throws DidCommException if the write fails
     */
    suspend fun setWhistleEstablished(did: String, established: Boolean): Unit = withContext(ioDispatcher) {
        onOpenInterface { navia -> navia.update(WHISTLE_ACCOUNTS, whistleAccountKey(did), whistleRecord(did, established)) }
    }

    private fun whistleRecord(did: String, established: Boolean): String = org.json.JSONObject().put(FIELD_DID, did).put(FIELD_ESTABLISHED, established).toString()

    private fun accountRecord(did: String): String = org.json.JSONObject().put(FIELD_DID, did).toString()

    /** Reads a registry through [read] and keeps the verdict in [verdicts]: an empty value is "no", every failure propagates. */
    private inline fun readVerdict(verdicts: ConcurrentHashMap<String, Boolean>, did: String, read: () -> String): Boolean {
        val verdict = read().isNotEmpty()
        verdicts[did] = verdict
        return verdict
    }

    /** Refuses a pack on the main socket from a whistle or mailbox DID; see [WhistleDidOnMainSocketException]. */
    private fun refuseOffMain(offMain: Boolean) {
        if (offMain) {
            Logger.e(TAG, "A pack from an account of its own socket was refused on the main socket")
            throw WhistleDidOnMainSocketException()
        }
    }

    /** Refuses a link pack from a DID that is neither a whistle nor a mailbox account. */
    private fun requireOffMain(offMain: Boolean) {
        require(offMain) { "A link pack needs a whistle or mailbox DID" }
    }

    /**
     * Packs [message] for the peer [to] as a sealed-sender forward for the peer's mediator,
     * opening Navia first when it is closed. The peer's DID document names its mediator: the
     * frame is anoncrypted to the routing key in it, and the result carries the id the mediator's
     * ACK or NACK names.
     *
     * The frame is handed back only when the DID document's service endpoint is this build's own
     * mediator ([mediatorOrigin]), the one socket the app has. A DID that names another mediator
     * is refused here, so no caller can put its frame on the own socket; delivery to another
     * mediator is not built yet.
     *
     * @param message The plaintext message
     * @param from The sender's DID
     * @param to The recipient's DID, not the mediator's
     * @return The frame to write to the own socket, with its ACK id
     * @throws ForeignMediatorException when the recipient's mediator is not this build's
     * @throws DidCommException if packing fails; [DidCommException.NotRoutable] when the
     *   recipient's DID document names no mediator
     */
    suspend fun packRouted(
        message: String,
        from: String,
        to: String,
    ): RoutedFrame = withContext(ioDispatcher) {
        // Sender/recipient DIDs stay out of the log: the metadata (who talks to whom)
        // is exactly what a source-protection threat model has to keep secret.
        Logger.d(TAG, "Packing routed message")
        val navia = getInterface()
        val sender = ratchet?.speakingAs(from) ?: from
        // Before outboundMessage: the ratchet seal commits the session blob
        val mailbox = isMailboxDid(sender)
        refuseOffMain(!mailbox && isOffMainDid(sender))
        val packed = try {
            navia.packRouted(outboundMessage(message, sender, to), sender, to)
        } catch (e: DidCommException) {
            DiagLog.event(DiagCode.NAVIA_ERR, DiagKey.OP to DiagNaviaOp.PACK, DiagKey.ERR to naviaErr(e))
            throw e
        }
        val routed = ownMediatorOnly(packed).onItsOwnLink(mailbox, sender, to, message)
        Logger.d(TAG, "Routed message packed successfully, size: ${routed.frame.length}")
        routed
    }

    /**
     * Packs a routed message like [packRouted], on the Navia that is open right now. It never
     * opens Navia: the `delivered` receipt, a feature announcement and the resume of unconfirmed
     * invite accepts use it, and a pack after the app lock closed Navia would reopen the store
     * behind the login screen.
     *
     * @throws NaviaClosedException when Navia is not open, or the pack reaches an interface that
     *   [close] has begun to destroy
     * @throws ForeignMediatorException when the recipient's mediator is not this build's
     * @throws DidCommException if packing fails
     */
    suspend fun packRoutedIfOpen(
        message: String,
        from: String,
        to: String,
    ): RoutedFrame = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing routed message on an open Navia")
        val sender = ratchet?.speakingAs(from) ?: from
        val mailbox = isMailboxDidIfOpen(sender)
        refuseOffMain(!mailbox && isOffMainDidIfOpen(sender))
        val outbound = outboundMessage(message, sender, to)
        val packed = onOpenInterface { navia -> navia.packRouted(outbound, sender, to) }
        val routed = ownMediatorOnly(packed).onItsOwnLink(mailbox, sender, to, message)
        Logger.d(TAG, "Routed message packed successfully, size: ${routed.frame.length}")
        routed
    }

    /**
     * Packs the update-release probe: a trust-ping from [did] to itself, routed, **without** the
     * ratchet. The probe DID is never advertised and no peer ever receives the frame; the mediator
     * only checks the sender's build against `min_client` before it looks at the recipient. Refuses
     * anything but a trust-ping addressed from [did] to [did] alone, so no peer message can leave
     * bare through it.
     *
     * @throws IllegalArgumentException if [message] is not such a trust-ping
     */
    suspend fun packSelfProbeIfOpen(message: String, did: String): RoutedFrame = withContext(ioDispatcher) {
        val plain = buildDidCommMessage(message, did, did)
        require(plain.msgType == SELF_PROBE_TYPE) { "Only a trust-ping may be packed as the self probe" }
        refuseOffMain(isOffMainDidIfOpen(did))
        val packed = onOpenInterface { navia -> navia.packRouted(plain, did, did) }
        ownMediatorOnly(packed)
    }

    /**
     * Packs [message] for [to], a party the app talks to directly, as one authcrypted frame with
     * no forward, opening Navia first when it is closed. The mediator's frames use it: the AUTH,
     * every ACK, control and advertise frame, and the liveness probe. Navia sets the time fields.
     *
     * @param message The plaintext message
     * @param from The sender's DID
     * @param to The mediator's DID
     * @return The frame to write to the socket
     * @throws DidCommException if packing fails
     */
    suspend fun packDirect(
        message: String,
        from: String,
        to: String,
    ): String = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing direct message")
        val navia = getInterface()
        refuseOffMain(isOffMainDid(from))
        val packed = navia.packDirect(buildDidCommMessage(message, from, to), from, to)
        Logger.d(TAG, "Direct message packed successfully, size: ${packed.length}")
        packed
    }

    /**
     * Packs a direct message like [packDirect], on the Navia that is open right now. It never
     * opens Navia: the websocket ACK, the liveness probe and the control frames use it, and a pack
     * after the app lock closed Navia would reopen the store behind the login screen.
     *
     * @throws NaviaClosedException when Navia is not open, or the pack reaches an interface that
     *   [close] has begun to destroy
     * @throws DidCommException if packing fails
     */
    suspend fun packDirectIfOpen(
        message: String,
        from: String,
        to: String,
    ): String = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing direct message on an open Navia")
        refuseOffMain(isOffMainDidIfOpen(from))
        val packed = onOpenInterface { navia -> navia.packDirect(buildDidCommMessage(message, from, to), from, to) }
        Logger.d(TAG, "Direct message packed successfully, size: ${packed.length}")
        packed
    }

    /**
     * Packs [message] from the whistle or mailbox account [from] to the peer [to] as one authcrypted frame with no forward,
     * like [packDirectIfOpen] does for a main-socket DID. The result is a [PeerDirectPacked], which only a mailbox link takes,
     * so [refuseOffMain] stays as it is. Never opens Navia.
     *
     * @throws IllegalArgumentException when [from] is neither a whistle nor a mailbox DID
     * @throws NaviaClosedException when Navia is not open
     */
    suspend fun packPeerDirectIfOpen(message: String, from: String, to: String): PeerDirectPacked = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing a peer direct message for a link")
        requireOffMain(isOffMainDidIfOpen(from))
        PeerDirectPacked(from, onOpenInterface { navia -> navia.packDirect(buildDidCommMessage(message, from, to), from, to) })
    }

    /**
     * Packs [message] from the whistle account [from] to the peer [to] like [packRouted], for the
     * whistle link's socket: the result is a [WhistlePacked], which the main socket cannot take.
     * Opens Navia first when it is closed.
     *
     * @throws IllegalArgumentException when [from] is not a whistle DID
     * @throws ForeignMediatorException when the recipient's mediator is not this build's
     * @throws DidCommException if packing fails
     */
    suspend fun packWhistleRouted(message: String, from: String, to: String): WhistlePacked = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing a whistle routed message")
        val navia = getInterface()
        requireOffMain(isOffMainDid(from))
        val routed = ownMediatorOnly(navia.packRouted(outboundMessage(message, from, to), from, to))
        WhistlePacked(from, routed.frame, routed.ackId)
    }

    /**
     * [packWhistleRouted] on the Navia that is open right now; it never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     */
    suspend fun packWhistleRoutedIfOpen(message: String, from: String, to: String): WhistlePacked = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing a whistle routed message on an open Navia")
        requireOffMain(isOffMainDidIfOpen(from))
        val outbound = outboundMessage(message, from, to)
        val routed = ownMediatorOnly(onOpenInterface { navia -> navia.packRouted(outbound, from, to) })
        WhistlePacked(from, routed.frame, routed.ackId)
    }

    /**
     * Packs [message] from the whistle or mailbox account [from] to the mediator
     * ([BuildConfig.FIXED_MEDIATOR_DID]) like [packDirect]: the AUTH and the ACKs of the link. The
     * frame is stamped with [createdTimeSecs], the mediator's time read from the link's own
     * upgrade response, and never with the device's clock. Opens Navia first when it is closed.
     *
     * @throws IllegalArgumentException when [from] is neither a whistle nor a mailbox DID
     * @throws DidCommException if packing fails
     */
    suspend fun packWhistleDirect(message: String, from: String, createdTimeSecs: Long): WhistlePacked = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing a link direct message")
        val navia = getInterface()
        requireOffMain(isOffMainDid(from))
        val to = BuildConfig.FIXED_MEDIATOR_DID
        WhistlePacked(from, navia.packDirect(buildDidCommMessage(message, from, to, createdTimeSecs), from, to), null)
    }

    /**
     * [packWhistleDirect] on the Navia that is open right now; it never opens Navia.
     *
     * @throws NaviaClosedException when Navia is not open
     */
    suspend fun packWhistleDirectIfOpen(message: String, from: String, createdTimeSecs: Long): WhistlePacked = withContext(ioDispatcher) {
        Logger.d(TAG, "Packing a link direct message on an open Navia")
        requireOffMain(isOffMainDidIfOpen(from))
        val to = BuildConfig.FIXED_MEDIATOR_DID
        val packed = onOpenInterface { navia -> navia.packDirect(buildDidCommMessage(message, from, to, createdTimeSecs), from, to) }
        WhistlePacked(from, packed, null)
    }

    /**
     * The frame of [packed] for the own socket, or a refusal when its service endpoint is not the
     * own mediator's origin. Nothing leaves the manager for a frame this refuses.
     */
    private fun ownMediatorOnly(packed: PackedFrame): RoutedFrame {
        if (!MediatorOrigin.matches(packed.serviceEndpoint, mediatorOrigin.origin)) {
            Logger.w(TAG, "Routed frame refused: the recipient names another mediator")
            throw ForeignMediatorException()
        }
        return RoutedFrame(frame = packed.frame, ackId = packed.ackId)
    }

    /** A frame packed from a mailbox DID is marked for that mailbox's own link. */
    private fun RoutedFrame.onItsOwnLink(mailbox: Boolean, from: String, to: String, message: String): RoutedFrame {
        if (!mailbox) return this
        val type = try {
            org.json.JSONObject(message).optString("type")
        } catch (e: org.json.JSONException) {
            ""
        }
        return copy(via = from)
    }

    /** A bundle for a peer to start a ratchet session with [did] from; see [RatchetSealer.mintBundle]. */
    suspend fun mintRatchetBundle(did: String): PeerBundle = checkNotNull(ratchet) { "No ratchet layer" }.mintBundle(did)

    /** The pairs a frame was opened for; empty without the ratchet layer. */
    fun ratchetArrivals(): kotlinx.coroutines.flow.Flow<com.nyx.nyxchat.data.ratchet.SessionReady> = ratchet?.arrivals() ?: kotlinx.coroutines.flow.emptyFlow()

    /** New members of a group: see [RatchetSealer.peersAdded]. */
    suspend fun ratchetPeersAdded(ourGroupDid: String, memberDids: List<String>) {
        ratchet?.peersAdded(ourGroupDid, memberDids)
    }

    /** Members gone from a group: see [RatchetSealer.peersRemoved]. */
    suspend fun ratchetPeersRemoved(ourGroupDid: String, memberDids: List<String>) {
        ratchet?.peersRemoved(ourGroupDid, memberDids)
    }

    /** Starts the outbound ratchet session to [peerDid] from its [bundle]; see [RatchetSealer.startOutbound]. */
    suspend fun startRatchetSession(ourDid: String, peerDid: String, bundle: PeerBundle) {
        checkNotNull(ratchet) { "No ratchet layer" }.startOutbound(ourDid, peerDid, bundle)
    }

    /** Owes [peerDid] a resend of what [ourDid] sent it and no delivery came for. */
    suspend fun oweRatchetResend(ourDid: String, peerDid: String) {
        checkNotNull(ratchet) { "No ratchet layer" }.oweResend(ourDid, peerDid)
    }

    /** Moves the ratchet session to [oldPeerDid] over to [newPeerDid]; see [RatchetSealer.rebindPeer]. */
    suspend fun rebindRatchetPeer(ourDid: String, oldPeerDid: String, newPeerDid: String, bundle: PeerBundle, alongside: suspend () -> Unit) {
        checkNotNull(ratchet) { "No ratchet layer" }.rebindPeer(ourDid, oldPeerDid, newPeerDid, bundle, alongside)
    }

    /**
     * Whether a message from [from] to [to] waits for an Olm session: the pair has none yet. False
     * without the ratchet layer.
     */
    suspend fun awaitsRatchetSession(from: String, to: String): Boolean = ratchet?.let { it.awaits(it.speakingAs(from), to) } ?: false

    /**
     * What a routed pack hands to Navia: [buildDidCommMessage]'s message, sealed in the ratchet
     * unless its type goes bare. The session blob is committed before this returns.
     */
    private suspend fun outboundMessage(message: String, from: String, to: String): DidCommMessage {
        val plain = buildDidCommMessage(message, from, to)
        return ratchet?.seal(plain, from, to, sentAtOf(message)) ?: plain
    }

    /** The time [message] was written, when its envelope names one (a resend or a replay); null otherwise. */
    private fun sentAtOf(message: String): Long? = try {
        org.json.JSONObject(message).opt(RatchetWire.FIELD_SENT_AT).let { if (it is Int || it is Long) (it as Number).toLong() else null }
    } catch (e: Exception) {
        null
    }

    /**
     * The [DidCommMessage] every pack variant hands to Navia. The `id`, `type` and `body` come from
     * [message] when it is a JSON object, and the recipient from [to] alone. Text that is not a
     * JSON object becomes the body of a basic message with a fresh id. [createdTimeSecs] is set
     * only on the direct frames of a link, whose clock is the mediator's; otherwise Navia stamps the
     * frame itself.
     */
    private fun buildDidCommMessage(
        message: String,
        from: String,
        to: String,
        createdTimeSecs: Long? = null,
    ): DidCommMessage {
        // Parse the message to create DIDCommMessage structure
        val messageJson =
            try {
                org.json.JSONObject(message)
            } catch (e: Exception) {
                // If not valid JSON, create a simple message
                org.json.JSONObject().apply {
                    put("id", java.util.UUID.randomUUID().toString())
                    put("type", DidCommTypes.CHAT_MESSAGE)
                    put("body", message)
                }
            }

        val msgId = messageJson.optString("id", java.util.UUID.randomUUID().toString())
        val msgType = messageJson.optString("type", DidCommTypes.CHAT_MESSAGE)
        val msgBody = messageJson.optString("body", message)

        return DidCommMessage(
            id = msgId,
            msgType = msgType,
            body = msgBody,
            from = from,
            to = listOf(to),
            createdTime = createdTimeSecs?.toULong(),
        )
    }

    /**
     * Unpacks (decrypts) a DIDComm message on the Navia that is open right now. It never opens
     * Navia: the websocket decode stage uses it, and an unpack after the app lock closed Navia
     * would reopen the store behind the login screen.
     *
     * The message comes back only with its sender proven (an authcrypt layer whose key is the
     * `from`'s) and with `created_time` and `expires_time` set and current. A frame that fails any
     * of that throws: [DidCommException.SenderNotProven], [DidCommException.Expired] and
     * [DidCommException.NotYetValid] are verdicts on the frame and say that redelivery changes
     * nothing.
     *
     * @throws NaviaClosedException when Navia is not open, or the unpack reaches an interface that
     *   [close] has begun to destroy
     * @throws DidCommException if unpacking fails
     */
    suspend fun unpackIfOpen(packedMessage: String): UnpackedMessage = withContext(ioDispatcher) {
        Logger.d(TAG, "Unpacking message on an open Navia, size: ${packedMessage.length}")
        val unpacked = onOpenInterface { navia -> navia.unpack(packedMessage) }
        Logger.d(TAG, "Message unpacked successfully")
        unpacked
    }

    /**
     * Stores data in the encrypted database.
     *
     * @param category The category for organization
     * @param key The unique key
     * @param value The value to store
     * @throws DidCommException if storage fails
     */
    suspend fun insert(
        category: String,
        key: String,
        value: String,
    ): Unit = withContext(ioDispatcher) {
        // Only the category (a fixed bucket name) is logged. Keys are caller-supplied
        // identifiers — frequently DIDs — and values are secrets by construction.
        Logger.d(TAG, "Inserting data - category: $category")
        getInterface().insert(category, key, value)
        Logger.d(TAG, "Data inserted successfully")
    }

    /**
     * Retrieves data from the encrypted database.
     *
     * @param category The category to search in
     * @param key The key to retrieve
     * @return The stored value
     * @throws DidCommException if retrieval fails
     */
    suspend fun get(
        category: String,
        key: String,
    ): String = withContext(ioDispatcher) {
        Logger.d(TAG, "Getting data - category: $category")
        val value = getInterface().get(category, key)
        Logger.d(TAG, "Data retrieved successfully")
        value
    }

    /**
     * Reads a value like [get], from the Navia that is open right now. It never opens Navia: the
     * websocket decode stage's store probe uses it, and a read after the app lock closed Navia
     * would reopen the store behind the login screen.
     *
     * @throws NaviaClosedException when Navia is not open, or the read reaches an interface that
     *   [close] has begun to destroy
     * @throws DidCommException if retrieval fails
     */
    suspend fun getIfOpen(
        category: String,
        key: String,
    ): String = withContext(ioDispatcher) {
        Logger.d(TAG, "Getting data on an open Navia - category: $category")
        val value = onOpenInterface { navia -> navia.get(category, key) }
        Logger.d(TAG, "Data retrieved successfully")
        value
    }

    /**
     * Stores data like [insert], in the Navia that is open right now. It never opens Navia: the
     * resume of unconfirmed invite accepts writes with it, and it runs in the background, where a
     * write after the app lock closed Navia would reopen the store behind the login screen.
     *
     * @throws NaviaClosedException when Navia is not open, or the write reaches an interface that
     *   [close] has begun to destroy
     * @throws DidCommException if storage fails
     */
    suspend fun insertIfOpen(
        category: String,
        key: String,
        value: String,
    ): Unit = withContext(ioDispatcher) {
        Logger.d(TAG, "Inserting data on an open Navia - category: $category")
        onOpenInterface { navia -> navia.insert(category, key, value) }
        Logger.d(TAG, "Data inserted successfully")
    }

    /**
     * Updates data like [update], in the Navia that is open right now. It never opens Navia, for
     * the same callers and the same reason as [insertIfOpen].
     *
     * @throws NaviaClosedException when Navia is not open, or the write reaches an interface that
     *   [close] has begun to destroy
     * @throws DidCommException if update fails
     */
    suspend fun updateIfOpen(
        category: String,
        key: String,
        value: String,
    ): Unit = withContext(ioDispatcher) {
        Logger.d(TAG, "Updating data on an open Navia - category: $category")
        onOpenInterface { navia -> navia.update(category, key, value) }
        Logger.d(TAG, "Data updated successfully")
    }

    /**
     * Removes data like [remove], from the Navia that is open right now. It never opens Navia, for
     * the same callers and the same reason as [insertIfOpen].
     *
     * @throws NaviaClosedException when Navia is not open, or the removal reaches an interface
     *   that [close] has begun to destroy
     * @throws DidCommException if removal fails
     */
    suspend fun removeIfOpen(
        category: String,
        key: String,
    ): Unit = withContext(ioDispatcher) {
        Logger.d(TAG, "Removing data on an open Navia - category: $category")
        onOpenInterface { navia -> navia.remove(category, key) }
        Logger.d(TAG, "Data removed successfully")
    }

    /**
     * Deletes the private keys of [did], a DID of ours made by [generateDid] that nothing sends
     * from or receives on any more, from the Navia that is open right now. It never opens Navia:
     * its caller runs in the background, where opening the store after the app lock closed it would
     * reopen it behind the login screen.
     *
     * navia 1.5.0 has no call that deletes a DID. [generateDid] stores the DID's two private keys
     * as entries of the store's `secret` category named `<did>#key-1` and `<did>#key-2`, and the
     * store's `remove` takes that category. A key that is already gone counts as deleted, so a
     * deletion that a crash cut off between the two keys can run again. Once they are gone nothing
     * can be packed from [did] or unpacked for it.
     *
     * @throws NaviaClosedException when Navia is not open, or the removal reaches an interface
     *   that [close] has begun to destroy
     * @throws DidCommException when the store fails for any other reason
     */
    suspend fun removeDidKeysIfOpen(did: String): Unit = withContext(ioDispatcher) {
        // The DID stays out of the log, as everywhere in this class
        Logger.d(TAG, "Removing the keys of a DID on an open Navia")
        for (fragment in GENERATED_KEY_FRAGMENTS) {
            try {
                onOpenInterface { navia -> navia.remove(SECRET_CATEGORY, "$did#$fragment") }
            } catch (e: DidCommException.DatabaseException) {
                if (e.message?.contains(ENTRY_NOT_FOUND, ignoreCase = true) != true) throw e
            }
        }
        // The ratchet's account, sessions and pinned keys of the DID go with its keys
        ratchet?.forget(did)
        Logger.d(TAG, "Keys removed")
    }

    /**
     * Runs [call] on the Navia that is open right now, read once, and never opens it.
     *
     * A call already inside Navia when [close] destroys that interface holds its own reference on
     * the native side and finishes normally. A call that reaches the interface once [close] has
     * begun to destroy it is refused by UniFFI with an [IllegalStateException] ("... object has
     * already been destroyed"), while [close] is still inside `destroy()` and the interface is
     * still published. Only [close] destroys a published interface, and it holds [initMutex] from
     * before `destroy()` until it has unpublished it. So an IllegalStateException first waits for
     * [initMutex], which lets a close under way finish, and is reported as [NaviaClosedException]
     * when the interface read here is no longer the published one, closed or replaced. Any other
     * failure, and a [CancellationException] (itself an IllegalStateException), reaches the caller
     * unchanged.
     *
     * @throws NaviaClosedException when no Navia is open, or [call] reached an interface that
     *   [close] had begun to destroy, or that was closed or replaced by the time it failed
     */
    private suspend inline fun <T> onOpenInterface(call: (DidComInterface) -> T): T {
        val snapshot = naviaInterface ?: throw NaviaClosedException()
        try {
            return call(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            if (e is NaviaClosedException) throw e
            // A close still inside destroy() has not unpublished the snapshot yet; its lock is
            // released only once it has.
            initMutex.withLock { }
            if (naviaInterface !== snapshot) throw NaviaClosedException()
            throw e
        }
    }

    /**
     * Updates existing data in the encrypted database.
     *
     * @param category The category containing the data
     * @param key The key to update
     * @param value The new value
     * @throws DidCommException if update fails
     */
    suspend fun update(
        category: String,
        key: String,
        value: String,
    ): Unit = withContext(ioDispatcher) {
        Logger.d(TAG, "Updating data - category: $category")
        getInterface().update(category, key, value)
        Logger.d(TAG, "Data updated successfully")
    }

    /**
     * Removes data from the encrypted database.
     *
     * @param category The category containing the data
     * @param key The key to remove
     * @throws DidCommException if removal fails
     */
    suspend fun remove(
        category: String,
        key: String,
    ): Unit = withContext(ioDispatcher) {
        Logger.d(TAG, "Removing data - category: $category")
        getInterface().remove(category, key)
        Logger.d(TAG, "Data removed successfully")
    }

    /**
     * Inserts multiple key-value pairs in a single batch operation.
     * This is more efficient than multiple individual inserts.
     *
     * @param category The category for all items
     * @param items List of key-value pairs to insert
     * @throws DidCommException if insertion fails
     */
    suspend fun insertBatch(
        category: String,
        items: List<Pair<String, String>>,
    ): Unit = withContext(ioDispatcher) {
        Logger.d(TAG, "Batch inserting ${items.size} items into category: $category")
        val keyValues =
            items.map { (key, value) ->
                KeyValue(key = key, value = value, metadata = null)
            }
        getInterface().insertBatch(category, keyValues)
        Logger.d(TAG, "Batch insert completed successfully")
    }

    /**
     * Retrieves multiple values in a single batch operation.
     * This is more efficient than multiple individual gets.
     *
     * @param category The category to search in
     * @param keys List of keys to retrieve
     * @return Map of key to value for found items
     * @throws DidCommException if retrieval fails
     */
    suspend fun getBatch(
        category: String,
        keys: List<String>,
    ): Map<String, String> = withContext(ioDispatcher) {
        Logger.d(TAG, "Batch getting ${keys.size} items from category: $category")
        val results = getInterface().getBatch(category, keys)
        val resultMap = results.associate { it.key to it.value }
        Logger.d(TAG, "Batch get completed, found ${resultMap.size} items")
        resultMap
    }

    /**
     * Every entry of [category], as the store holds it: the key and the raw value bytes.
     *
     * Read-only, for the backup archive. The values are secrets in some categories, so nothing
     * about them is logged, and the caller owns the returned arrays and wipes them.
     *
     * @throws DidCommException if the store cannot be read
     */
    suspend fun exportEntries(category: String): List<RawEntry> = withContext(ioDispatcher) {
        Logger.d(TAG, "Exporting entries - category: $category")
        getInterface().exportEntries(category)
    }

    /**
     * Writes [entries] into [category] as they are, bytes untouched.
     *
     * Not atomic, and it fails on a key that already exists, so it is for a fresh store only
     * (a restore on a new install). Unlike [insertBatch] it does not encode the values again.
     *
     * @throws DidCommException if a write fails
     */
    suspend fun importEntries(
        category: String,
        entries: List<RawEntry>,
    ): Unit = withContext(ioDispatcher) {
        Logger.d(TAG, "Importing ${entries.size} entries - category: $category")
        getInterface().importEntries(category, entries)
    }

    /**
     * The 32-byte archive key for [passphrase] under Argon2id with [salt] and [params].
     *
     * The passphrase is normalised to NFKC and taken as UTF-8, so the same words typed on another
     * keyboard give the same key. Every byte array made on the way is zeroed in `finally`, and the
     * caller wipes its own [passphrase] and the returned key. A `String` the normaliser makes
     * cannot be wiped; it is dropped as soon as the bytes are taken.
     *
     * @throws DidCommException if the parameters are refused or the derivation fails
     */
    suspend fun deriveBackupKey(
        passphrase: CharArray,
        salt: ByteArray,
        params: Argon2Params,
    ): ByteArray = withContext(ioDispatcher) {
        var passphraseBytes: ByteArray? = null
        try {
            passphraseBytes = Normalizer.normalize(CharBuffer.wrap(passphrase), Normalizer.Form.NFKC).toByteArray(Charsets.UTF_8)
            deriveKeyArgon2id(passphraseBytes, salt, params.memoryKib.toUInt(), params.iterations.toUInt(), params.parallelism.toUInt())
        } finally {
            passphraseBytes?.fill(0)
        }
    }

    /**
     * Closes the Navia interface and releases resources.
     *
     * This should be called when the service is no longer needed.
     * After calling this method, the manager must be re-initialized
     * before use.
     */
    suspend fun close() {
        // destroy() drops into the Rust library over JNI and blocks for as long as that
        // takes. Pin it to ioDispatcher so a caller on Main (app lock, logout) cannot
        // stall the frame it is drawing.
        withContext(ioDispatcher) {
            initMutex.withLock {
                try {
                    naviaInterface?.destroy()
                    Logger.d(TAG, "Navia closed successfully")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Error closing Navia: ${e.javaClass.simpleName}")
                } finally {
                    naviaInterface = null
                    isInitialized = false
                    whistleVerdicts.clear()
                    mailboxVerdicts.clear()
                }
            }
        }
    }

    /**
     * Checks if Navia is currently initialized.
     *
     * @return true if initialized, false otherwise
     */
    fun isInitialized(): Boolean = isInitialized
}
