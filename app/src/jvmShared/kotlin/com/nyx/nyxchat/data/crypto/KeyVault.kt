package com.nyx.nyxchat.data.crypto

import com.google.crypto.tink.subtle.Hkdf
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import com.nyx.nyxchat.data.security.BiometricOpenFailure
import com.nyx.nyxchat.data.security.KeystoreLockStateStaleException
import com.nyx.nyxchat.data.security.UnlockedDeviceBindingRefusedException
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.auth.UnwrappedKeys
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.hidden.HiddenCodeTagger
import com.nyx.nyxchat.domain.security.PresenceState
import com.nyx.nyxchat.domain.security.PresenceStateStore
import com.nyx.nyxchat.domain.security.VaultDestroyer
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The key vault: `noBackupFilesDir/nyx_keyvault.bin`, which holds the SQLCipher passphrase and the
 * Navia seed (32 bytes each) wrapped under the PIN's KEK ([PinKek]) and, optionally, under a
 * biometric Keystore key ([BiometricKeyWrap]). The layout is [KeyVaultFile]'s.
 *
 * The vault is also the PIN's verifier: a PIN is right when its KEK opens the PIN block, which the
 * AES-GCM tag tells. `SecurityRepositoryImpl` wraps the attempt counter and lockout around
 * [unlockWithPin]. A successful unlock [KeyGate.load]s the keys; whoever called it decides when to
 * [KeyGate.open]. The gate zeroes the keys at the session close.
 *
 * The vault has a third slot, the duress PIN's, that is always there. One PIN check derives both
 * KEKs from one Argon2 run and one Keystore MAC and always tries both blocks, so the work is the
 * same whatever is typed and whether or not a duress PIN is set. A PIN that opens the duress block
 * destroys the vault under the same lock ([Unlock.Duress]) before anything else can run.
 *
 * Every vault read and write is serialised, and every write is a temp file, a sync and an atomic
 * rename, so a process killed in the middle leaves the old vault or the new one, never a torn one.
 * Argon2, the Keystore and the file work run on the IO dispatcher. Every intermediate array, the
 * KEK, the 64-byte key block and each copy, is zeroed in `finally`; logs carry type names only.
 *
 * The PIN block's AES key is a [SecretKeySpec], which copies the KEK where this class cannot reach
 * it; the same holds for the JCA's own copy inside the cipher.
 *
 * The vault also makes the tag of the secret code that reveals the hidden chats ([hiddenCodeTag]),
 * keyed from the same data keys. It adds nothing to the file: the tag is stored in the database, and a
 * PIN change keeps it because the keys do not change.
 */
@Singleton
class KeyVault
internal constructor(
    private val vaultFile: File,
    private val strayStores: () -> List<File>,
    private val pinKek: PinKek,
    private val biometricKeyWrap: BiometricKeyWrap,
    private val keyGate: KeyGate,
    private val ioDispatcher: CoroutineDispatcher,
    private val syncDirectory: (File) -> Unit = ::fsyncDirectory,
    private val clockMs: () -> Long = ::nowMs,
    private val random: SecureRandom = SecureRandom(),
    private val onCreated: () -> Unit = {},
) : PinProtector,
    HiddenCodeTagger,
    VaultDestroyer {

    @Inject
    constructor(
        storage: VaultStorage,
        pinKek: PinKek,
        biometricKeyWrap: BiometricKeyWrap,
        keyGate: KeyGate,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        presenceStore: PresenceStateStore,
    ) : this(
        vaultFile = storage.vaultFile,
        strayStores = storage::strayStores,
        pinKek = pinKek,
        biometricKeyWrap = biometricKeyWrap,
        keyGate = keyGate,
        ioDispatcher = ioDispatcher,
        syncDirectory = storage::syncDirectory,
        // A new vault never inherits an old presence deadline: an overdue state must not erase a restored account
        onCreated = { presenceStore.save(PresenceState.OFF, durable = true) },
    )

    /** What an unlock found. */
    sealed interface Unlock {
        /** The keys are in the [KeyGate], loaded and not yet open. */
        data object Opened : Unlock

        /** The PIN is wrong, or the biometric block does not open. Counts as a failed attempt. */
        data object Mismatch : Unlock

        /** The vault could not be checked: unreadable file, lost or failing Keystore key. Says nothing about the PIN. */
        data object Unverifiable : Unlock

        /**
         * The biometric block could not be opened because the Keystore dropped the idle operation
         * (`INVALID_OPERATION_HANDLE`), as StrongBox does when the prompt waits. The block is intact;
         * a new cipher and prompt may open it.
         */
        data object OperationExpired : Unlock

        /**
         * The Keystore refused the authorised cipher (`KEY_USER_NOT_AUTHENTICATED`), as some StrongBox
         * firmware does for every operation. The block is intact; the key needs re-creating without StrongBox.
         */
        data object NotAuthenticated : Unlock

        /**
         * The Keystore refuses the KEK key's unlocked-device binding while the phone is unlocked:
         * the phone was unlocked in a way that left the Keystore locked (a fingerprint, on some
         * phones). Says nothing about the PIN; an unlock of the phone with its PIN or pattern lets
         * the next try through, and the vault then moves to the unbound key ([moveToUnboundKeyIfDue]),
         * unless only the lock state the Keystore keeps was stale ([KeystoreLockStateStaleException]).
         */
        data object DeviceUnlockNeeded : Unlock

        /**
         * The PIN is the duress PIN. The vault is already destroyed (the KEK MAC key, the biometric
         * key and the file) and the gate holds nothing; the caller erases the rest of the phone.
         */
        data object Duress : Unlock
    }

    /** What [rewrapPin] did. */
    sealed interface Rewrap {
        /** The PIN is changed. [duressCleared] is true when a duress PIN was set and is now gone. */
        data class Done(val duressCleared: Boolean) : Rewrap

        data object WrongPin : Rewrap

        /** The current PIN was the duress PIN: the vault is destroyed and nothing was changed. */
        data object Duress : Rewrap
    }

    /** What [setDuressPin] and [clearDuressPin] did. */
    enum class DuressChange {
        Done,
        WrongPin,

        /** The current PIN was the duress PIN: the vault is destroyed and nothing was changed. */
        Duress,

        /** The new duress PIN opens the PIN block, so it is the PIN itself. */
        SameAsPin,

        /** The new duress PIN is not a PIN the app accepts. */
        InvalidPin,
    }

    companion object {
        const val FILE_NAME = "nyx_keyvault.bin"
        private const val UNBOUND_MOVE_MARKER = "nyx_keyvault.unbound-due"

        /** The stored PIN record once the vault is the PIN's verifier. */
        const val RECORD_MARKER = "v3:vault"

        private const val MOVE_WAIT_MS = 10 * 60_000L

        private const val GCM_TAG_BITS = 128
        private const val MARK_KEY_BYTES = 32
        private val MARK_INFO = "nyx-duress-mark-v1".toByteArray(Charsets.US_ASCII)
        private val DROPPED_MARK_INFO = "nyx-duress-moved-v1".toByteArray(Charsets.US_ASCII)
        private val HIDDEN_CODE_INFO = "nyx-hidden-code-v1".toByteArray(Charsets.US_ASCII)

        private val logger = Logger.taggedLogger<KeyVault>()
    }

    /** Serialises every read-modify-write of the file. */
    private val fileMutex = Mutex()

    override suspend fun hasVault(): Boolean = withContext(ioDispatcher) { vaultFile.isFile }

    /** True when the vault carries a biometric block. False when there is no vault. */
    suspend fun hasBiometricBlock(): Boolean = withContext(ioDispatcher) {
        fileMutex.withLock { readOrNull()?.header?.hasBiometricBlock == true }
    }

    /** The IV of the biometric block, or null when there is none. */
    suspend fun biometricIv(): ByteArray? = withContext(ioDispatcher) {
        fileMutex.withLock { readOrNull()?.takeIf { it.header.hasBiometricBlock }?.bioIv?.copyOf() }
    }

    /**
     * Opens the vault with [pin] and loads the keys into the [KeyGate]; the caller decides when to
     * open it.
     */
    suspend fun unlockWithPin(pin: String): Unlock = withContext(ioDispatcher) {
        fileMutex.withLock {
            unlockLocked(pin).also { if (it == Unlock.Opened) withContext(NonCancellable) { moveToUnboundKeyIfDue(pin) } }
        }
    }

    /** Marks that the KEK key's binding was refused, so the vault moves off it. */
    private val unboundMoveMarker: File get() = File(vaultFile.parentFile, UNBOUND_MOVE_MARKER)

    /** When this process generated the unbound key, and when a step of the move last failed in it; null when neither happened. */
    private var unboundKeyMadeAt: Long? = null
    private var moveFailedAt: Long? = null

    /** The keys in the gate came with the PIN, not with a fingerprint. */
    private var openedWithPin = false

    /**
     * Moves the vault to the key made without the unlocked-device binding, where the bound key is
     * retired ([PinKek.boundKeyRetired]) or was refused ([Unlock.DeviceUnlockNeeded]). Each PIN unlock
     * that opens takes one step:
     * 1. the unbound key is generated;
     * 2. the vault is written under it with [VaultHeader.FLAG_KEK_UNBOUND], after the new bytes opened
     *    with the PIN. This waits for a later process or for [MOVE_WAIT_MS], so that the key is on the
     *    disk before a file names it.
     *
     * Nothing here is irreversible: the bound key stays, so the old file still opens if a power cut
     * brings it back, and it goes with the vault ([PinKek.destroyKey]). Never fails the unlock; a step
     * that failed is tried again after [MOVE_WAIT_MS] or in the next process.
     *
     * A duress PIN does not survive step 2, since its slot can only be written with that PIN. The slot's
     * mark then says so ([duressPinDropped]); the work, the file and the log line are the same without one.
     */
    private suspend fun moveToUnboundKeyIfDue(pin: String) {
        if (!waitedSince(moveFailedAt)) return
        try {
            val current = readStrict()?.takeIf(::leavesBoundKey) ?: return
            if (!unboundKeyUsable()) {
                pinKek.prepareUnboundKey()
                unboundKeyMadeAt = clockMs()
            } else if (waitedSince(unboundKeyMadeAt)) {
                moveToUnboundKey(pin, current)
            }
        } catch (e: Throwable) {
            moveFailedAt = clockMs()
            logger.security("Vault KEK could not be moved to the unbound key: ${e.javaClass.simpleName}")
        }
    }

    /**
     * True when a PIN unlock now would take a step of [moveToUnboundKeyIfDue], which an unlock with a
     * fingerprint cannot. Reads the file and asks the Keystore nothing.
     */
    suspend fun moveWaitsForPin(): Boolean = withContext(ioDispatcher) {
        fileMutex.withLock {
            waitedSince(moveFailedAt) && waitedSince(unboundKeyMadeAt) && readOrNull()?.let(::leavesBoundKey) == true
        }
    }

    private fun leavesBoundKey(file: VaultFile): Boolean = !file.header.noDeviceKey && !file.header.kekUnbound && (pinKek.boundKeyRetired || unboundMoveMarker.exists())

    /** Asked only while the file is under the bound key: an unbound key that throws opens nothing, so it goes and a new one is made. */
    private fun unboundKeyUsable(): Boolean = try {
        pinKek.unboundKeyReady()
    } catch (e: Exception) {
        pinKek.destroyUnboundKey()
        false
    }

    private fun waitedSince(step: Long?): Boolean = step == null || clockMs() - step >= MOVE_WAIT_MS

    private suspend fun moveToUnboundKey(pin: String, current: VaultFile) {
        var keys: UnwrappedKeys? = null
        var droppedMark: ByteArray? = null
        try {
            keys = keyGate.snapshot()
            val duressWasSet = markMatches(current, keys, MARK_INFO)
            val header = VaultHeader(current.header.flags or VaultHeader.FLAG_KEK_UNBOUND, current.header.memoryKib, current.header.iterations, current.header.parallelism, randomBytes(VaultHeader.SALT_BYTES))
            val wrapped = wrapPin(pin, header, keys, bio = current, createKey = false)
            droppedMark = markOf(keys, DROPPED_MARK_INFO, wrapped.duressNonce, wrapped.duressCt)
            val moved = wrapped.withDuress(wrapped.duressNonce, wrapped.duressCt, if (duressWasSet) droppedMark else wrapped.duressMark)
            val bytes = KeyVaultFile.encode(moved)
            if (!holds(bytes, pin, keys)) {
                pinKek.destroyUnboundKey()
                throw GeneralSecurityException("The moved vault does not open")
            }
            write(moved)
            if (!vaultFile.readBytes().contentEquals(bytes)) {
                write(current)
                throw IOException("The moved vault reads back differently")
            }
            logger.security("Vault KEK moved to the key without the unlocked-device binding")
        } finally {
            keys?.zero()
            droppedMark?.fill(0)
        }
    }

    /** True when [bytes] are a vault that [pin] opens and that holds [keys]. */
    private suspend fun holds(bytes: ByteArray, pin: String, keys: UnwrappedKeys): Boolean {
        val file = KeyVaultFile.decode(bytes)
        var keks: VaultKeks? = null
        var block: ByteArray? = null
        var expected: ByteArray? = null
        try {
            keks = pinKek.derive(pin, file.header, createKey = false) ?: return false
            block = open(keks.pin, file.pinNonce, file.header.aad(), file.pinCt)
            expected = keys.toBlock()
            return MessageDigest.isEqual(expected, block)
        } catch (e: BadPaddingException) {
            return false
        } finally {
            keks?.zero()
            block?.fill(0)
            expected?.fill(0)
        }
    }

    private suspend fun unlockLocked(pin: String): Unlock {
        val file = readOrNull() ?: return Unlock.Unverifiable
        val started = nowMs()
        var keks: VaultKeks? = null
        var block: ByteArray? = null
        var duressBlock: ByteArray? = null
        try {
            keks = try {
                pinKek.derive(pin, file.header, createKey = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnlockedDeviceBindingRefusedException) {
                logger.security("Vault KEK key refused: the phone is unlocked but its Keystore is not")
                try {
                    unboundMoveMarker.createNewFile()
                } catch (markerFailure: IOException) {
                    logger.security("Vault KEK move could not be scheduled: ${markerFailure.javaClass.simpleName}")
                }
                return Unlock.DeviceUnlockNeeded
            } catch (e: KeystoreLockStateStaleException) {
                logger.security("Vault KEK key refused: the Keystore takes the unlocked phone for locked")
                return Unlock.DeviceUnlockNeeded
            } catch (e: Exception) {
                // A Keystore that cannot be used (a key needing an unlocked device, an OEM bug, a
                // daemon that fails) says nothing about the PIN: never a mismatch.
                logger.security("Vault KEK could not be derived: ${e.javaClass.simpleName}")
                return Unlock.Unverifiable
            }
            if (keks == null) {
                logger.security("KEK MAC key missing; the vault cannot be checked")
                return Unlock.Unverifiable
            }
            // Both blocks are always opened, one after the other, with no return in between: what
            // the PIN is cannot show in the time this takes, nor in whether a duress PIN is set
            var pinFailure: GeneralSecurityException? = null
            block = try {
                open(keks.pin, file.pinNonce, file.header.aad(), file.pinCt)
            } catch (e: BadPaddingException) {
                null
            } catch (e: GeneralSecurityException) {
                pinFailure = e
                null
            }
            duressBlock = try {
                open(keks.duress, file.duressNonce, KeyVaultFile.duressAad(file.header), file.duressCt)
            } catch (e: GeneralSecurityException) {
                // Not a block that opens, whatever the reason
                null
            }
            if (block != null) {
                keyGate.load(UnwrappedKeys.fromBlock(block))
                openedWithPin = true
                logger.d("Vault opened with the PIN in ${nowMs() - started} ms; data keys loaded")
                return Unlock.Opened
            }
            if (pinFailure != null) {
                logger.security("Vault PIN block could not be opened: ${pinFailure.javaClass.simpleName}")
                return Unlock.Unverifiable
            }
            if (duressBlock != null) {
                // No log line: nothing says this happened
                destroyLocked()
                return Unlock.Duress
            }
            logger.d("Vault PIN did not match")
            return Unlock.Mismatch
        } finally {
            keks?.zero()
            block?.fill(0)
            duressBlock?.fill(0)
        }
    }

    /**
     * The crypto-erase without an unlock, for the presence check: the same steps as the duress
     * unlock's, needing no PIN. Nothing is thrown and nothing is logged.
     */
    override suspend fun destroy() {
        withContext(ioDispatcher) { fileMutex.withLock { destroyLocked() } }
    }

    /**
     * The crypto-erase of a duress unlock, under [fileMutex]: the KEK MAC key (no KEK can be
     * derived again, so a copy of the vault is worthless), the biometric wrap key, then the vault
     * file overwritten and deleted. Every step is tried whatever the one before did, none logs, and
     * nothing is thrown.
     */
    private fun destroyLocked() {
        silently { pinKek.destroyKey() }
        silently { unboundMoveMarker.delete() }
        silently { biometricKeyWrap.delete() }
        val temp = File(vaultFile.parentFile, "$FILE_NAME.tmp")
        silently { overwriteWithRandom(vaultFile) }
        silently { overwriteWithRandom(temp) }
        silently { vaultFile.delete() }
        silently { temp.delete() }
        silently { vaultFile.parentFile?.let(syncDirectory) }
    }

    private inline fun silently(step: () -> Unit) {
        try {
            step()
        } catch (e: Exception) {
            // The duress path leaves no trace, not even that a step failed
        }
    }

    /** Replaces the bytes of [file], when there is one, with random bytes of the same length and syncs them. */
    private fun overwriteWithRandom(file: File) {
        if (!file.isFile) return
        RandomAccessFile(file, "rw").use { out ->
            out.write(randomBytes(file.length().toInt()))
            out.fd.sync()
        }
    }

    /**
     * Makes the vault for a new PIN, from PIN setup, and opens the gate with its keys. When the
     * gate already holds keys (the user went back to the PIN step) those same keys are re-wrapped;
     * otherwise 64 random bytes are drawn, and the Room database and the Navia store are deleted
     * if present, because no vault can open them (an onboarding that never finished).
     *
     * @throws Exception when the Keystore or the file system fails; nothing is opened then
     */
    suspend fun create(pin: String) {
        withContext(ioDispatcher) {
            fileMutex.withLock {
                var keys: UnwrappedKeys? = null
                var handedToGate = false
                val reuse = keyGate.holdsKeys
                try {
                    val existing = readStrict()
                    check(existing?.header?.committed != true) { "A committed key vault is never replaced" }
                    // No vault depends on the KEK keys yet: every new vault starts from a fresh key
                    pinKek.destroyKey()
                    unboundMoveMarker.delete()
                    if (reuse) {
                        keys = keyGate.snapshot()
                    } else {
                        keys = UnwrappedKeys(randomBytes(UnwrappedKeys.KEY_BYTES), randomBytes(UnwrappedKeys.KEY_BYTES))
                        deleteStrayStores()
                    }
                    // The same keys keep the biometric block they already have, and its flag
                    val kept = existing?.takeIf { reuse && it.header.hasBiometricBlock }
                    val params = pinKek.defaultParams()
                    val header = VaultHeader(createFlags(existing, kept), params.memoryKib, params.iterations, params.parallelism, randomBytes(VaultHeader.SALT_BYTES))
                    val started = nowMs()
                    write(wrapPin(pin, header, keys, bio = kept))
                    onCreated()
                    logger.d(
                        "Vault created: ${if (reuse) "held" else "new"} data keys wrapped under the PIN with Argon2id " +
                            "m=${params.memoryKib} KiB t=${params.iterations} p=${params.parallelism} " +
                            "in ${nowMs() - started} ms; biometric block kept: ${kept != null}",
                    )
                    if (!reuse) {
                        keyGate.load(keys)
                        handedToGate = true
                    }
                    keyGate.open()
                } finally {
                    if (!handedToGate) keys?.zero()
                }
            }
        }
    }

    /**
     * A vault being written again keeps the key mode its file records; only a first vault takes it from
     * the device. Where the bound key is retired, both go under the unbound one.
     */
    private fun createFlags(existing: VaultFile?, kept: VaultFile?): Int {
        val inherited = (kept?.header?.flags ?: 0) and VaultHeader.FLAG_NO_DEVICE_KEY.inv()
        val noDeviceKey = existing?.header?.noDeviceKey ?: !pinKek.deviceBound
        return when {
            noDeviceKey -> inherited or VaultHeader.FLAG_NO_DEVICE_KEY
            pinKek.boundKeyRetired -> inherited or VaultHeader.FLAG_KEK_UNBOUND
            else -> inherited
        }
    }

    override suspend fun commit() {
        withContext(ioDispatcher) {
            fileMutex.withLock {
                val current = readStrict() ?: return@withLock
                if (current.header.committed) return@withLock
                write(current.withHeader(current.header.withFlags(current.header.flags or VaultHeader.FLAG_COMMITTED)))
                logger.d("Vault committed")
            }
        }
    }

    override suspend fun hasCommittedVault(): Boolean = withContext(ioDispatcher) {
        fileMutex.withLock { readOrNull()?.header?.committed == true }
    }

    override suspend fun protect(pin: String): String {
        create(pin)
        return RECORD_MARKER
    }

    /**
     * Re-wraps the same keys under [newPin], with a fresh salt and nonce; the biometric block, its
     * IV and the flags are copied over byte for byte, since its associated data excludes the salt.
     * The duress slot is not carried over: it is bound to the salt, so the new file gets a fresh
     * random slot and mark, and a duress PIN that was set is gone ([Rewrap.Done.duressCleared]).
     *
     * @throws GeneralSecurityException when the vault cannot be checked or written; it is left as it is
     */
    suspend fun rewrapPin(currentPin: String, newPin: String): Rewrap = withContext(ioDispatcher) {
        fileMutex.withLock {
            when (unlockLocked(currentPin)) {
                Unlock.Mismatch -> return@withLock Rewrap.WrongPin
                Unlock.Duress -> return@withLock Rewrap.Duress
                Unlock.Unverifiable, Unlock.OperationExpired, Unlock.NotAuthenticated, Unlock.DeviceUnlockNeeded -> throw GeneralSecurityException("The vault could not be checked")
                Unlock.Opened -> Unit
            }
            val current = checkNotNull(readOrNull())
            var keys: UnwrappedKeys? = null
            try {
                keys = keyGate.snapshot()
                // One that the vault's move turned off is told here as well, when its notice was not confirmed
                val duressWasSet = markMatches(current, keys, MARK_INFO) or markMatches(current, keys, DROPPED_MARK_INFO)
                val params = pinKek.defaultParams()
                val header = VaultHeader(current.header.flags, params.memoryKib, params.iterations, params.parallelism, randomBytes(VaultHeader.SALT_BYTES))
                write(wrapPin(newPin, header, keys, bio = current, createKey = false))
                logger.d("Vault re-wrapped under the new PIN with a fresh salt")
                Rewrap.Done(duressCleared = duressWasSet)
            } finally {
                keys?.zero()
            }
        }
    }

    /**
     * True when a duress PIN is set. Readable only with the data keys: the answer is the vault's
     * mark recomputed under them, so it is false when the [KeyGate] holds none, and nothing on disk
     * says it. Needs no PIN, but the caller asks it only after a PIN step-up.
     */
    suspend fun duressPinSet(): Boolean = slotIsMarked(MARK_INFO)

    /**
     * True when the vault's move to the unbound key turned a duress PIN off and
     * [acknowledgeDuressPinDropped] was not called since. Readable only with the data keys, like
     * [duressPinSet], and only when the PIN opened them: a fingerprint can be taken from its owner, and
     * must not tell that there was a duress PIN.
     */
    suspend fun duressPinDropped(): Boolean = slotIsMarked(DROPPED_MARK_INFO) { openedWithPin }

    /** The person was told that the duress PIN is off: the slot and its mark become fresh random bytes. Needs no PIN. */
    suspend fun acknowledgeDuressPinDropped() {
        withContext(ioDispatcher) {
            fileMutex.withLock {
                var keys: UnwrappedKeys? = null
                try {
                    keys = keyGate.snapshot()
                    val current = readStrict() ?: return@withLock
                    if (markMatches(current, keys, DROPPED_MARK_INFO)) write(current.withEmptyDuressSlot())
                } finally {
                    keys?.zero()
                }
            }
        }
    }

    private suspend fun slotIsMarked(info: ByteArray, readable: () -> Boolean = { true }): Boolean = withContext(ioDispatcher) {
        fileMutex.withLock {
            if (!keyGate.holdsKeys || !readable()) return@withLock false
            val file = readOrNull() ?: return@withLock false
            var keys: UnwrappedKeys? = null
            try {
                keys = keyGate.snapshot()
                markMatches(file, keys, info)
            } catch (e: IllegalStateException) {
                // The gate closed between the check and the snapshot
                false
            } finally {
                keys?.zero()
            }
        }
    }

    /**
     * Sets the duress PIN to [duressPin], after checking [currentPin] against the vault; the
     * duress PIN replaces the one set before. The check is the one every PIN gets
     * ([unlockLocked]), so a duress PIN typed as [currentPin] destroys the vault.
     *
     * The duress PIN must be a PIN the app accepts ([PinPolicy.isValid]), and must not
     * be the PIN: it is derived like any PIN and refused when its KEK opens the PIN block, so two
     * spellings that normalise to the same string count as the same.
     *
     * @throws GeneralSecurityException when the vault cannot be checked or written; it is left as it is
     */
    suspend fun setDuressPin(currentPin: String, duressPin: String): DuressChange = withContext(ioDispatcher) {
        fileMutex.withLock {
            when (unlockLocked(currentPin)) {
                Unlock.Mismatch -> return@withLock DuressChange.WrongPin
                Unlock.Duress -> return@withLock DuressChange.Duress
                Unlock.Unverifiable, Unlock.OperationExpired, Unlock.NotAuthenticated, Unlock.DeviceUnlockNeeded -> throw GeneralSecurityException("The vault could not be checked")
                Unlock.Opened -> Unit
            }
            val current = checkNotNull(readOrNull())
            if (!PinPolicy.isValid(duressPin)) return@withLock DuressChange.InvalidPin
            var keks: VaultKeks? = null
            var keys: UnwrappedKeys? = null
            var pinBlock: ByteArray? = null
            var filler: ByteArray? = null
            try {
                keks = pinKek.derive(duressPin, current.header, createKey = false) ?: throw GeneralSecurityException("KEK MAC key unavailable")
                pinBlock = try {
                    open(keks.pin, current.pinNonce, current.header.aad(), current.pinCt)
                } catch (e: BadPaddingException) {
                    null
                }
                if (pinBlock != null) return@withLock DuressChange.SameAsPin
                keys = keyGate.snapshot()
                filler = randomBytes(UnwrappedKeys.BLOCK_BYTES)
                val nonce = randomBytes(KeyVaultFile.NONCE_BYTES)
                val ct = seal(keks.duress, nonce, KeyVaultFile.duressAad(current.header), filler)
                write(current.withDuress(nonce, ct, markOf(keys, MARK_INFO, nonce, ct)))
                DuressChange.Done
            } finally {
                keks?.zero()
                keys?.zero()
                pinBlock?.fill(0)
                filler?.fill(0)
            }
        }
    }

    /**
     * Turns the duress PIN off after checking [currentPin]: the slot and its mark become fresh
     * random bytes. A duress PIN typed as [currentPin] destroys the vault, as in [setDuressPin].
     *
     * @throws GeneralSecurityException when the vault cannot be checked or written; it is left as it is
     */
    suspend fun clearDuressPin(currentPin: String): DuressChange = withContext(ioDispatcher) {
        fileMutex.withLock {
            when (unlockLocked(currentPin)) {
                Unlock.Mismatch -> return@withLock DuressChange.WrongPin
                Unlock.Duress -> return@withLock DuressChange.Duress
                Unlock.Unverifiable, Unlock.OperationExpired, Unlock.NotAuthenticated, Unlock.DeviceUnlockNeeded -> throw GeneralSecurityException("The vault could not be checked")
                Unlock.Opened -> Unit
            }
            val current = checkNotNull(readOrNull())
            write(current.withEmptyDuressSlot())
            DuressChange.Done
        }
    }

    /**
     * Wraps the keys the [KeyGate] holds under [cipher], an encrypt cipher the biometric prompt has
     * authorised, and sets the biometric flag.
     *
     * @throws Exception when the cipher refuses or the file cannot be written; the vault is left as it is
     */
    suspend fun addBiometricBlock(cipher: Cipher) {
        withContext(ioDispatcher) {
            fileMutex.withLock {
                logger.d("Adding the biometric block")
                val current = readOrNull() ?: throw IOException("No vault")
                var keys: UnwrappedKeys? = null
                var block: ByteArray? = null
                try {
                    keys = keyGate.snapshot()
                    block = keys.toBlock()
                    val iv = cipher.iv
                    cipher.updateAAD(KeyVaultFile.bioAad(iv))
                    val ct = cipher.doFinal(block)
                    val header = current.header.withFlags(current.header.flags or VaultHeader.FLAG_BIO)
                    write(current.withBio(header, iv, ct))
                } finally {
                    keys?.zero()
                    block?.fill(0)
                }
            }
        }
    }

    /** Clears the biometric block and deletes its Keystore key. Needs no PIN. */
    suspend fun removeBiometricBlock() {
        withContext(ioDispatcher) {
            fileMutex.withLock {
                logger.d("Removing the biometric block")
                val current = readOrNull()
                if (current != null && current.header.hasBiometricBlock) {
                    val header = current.header.withFlags(current.header.flags and VaultHeader.FLAG_BIO.inv())
                    write(current.withBio(header, ByteArray(KeyVaultFile.NONCE_BYTES), ByteArray(KeyVaultFile.CT_BYTES)))
                }
                biometricKeyWrap.delete()
            }
        }
    }

    /**
     * Opens the biometric block with [cipher], a decrypt cipher the prompt has authorised, and
     * loads the keys into the gate. [Unlock.Mismatch] when the block does not authenticate, which
     * the caller treats as an invalidated key.
     */
    suspend fun unlockWithBiometric(cipher: Cipher): Unlock = withContext(ioDispatcher) {
        fileMutex.withLock {
            val file = readOrNull()?.takeIf { it.header.hasBiometricBlock } ?: return@withLock Unlock.Unverifiable
            var block: ByteArray? = null
            try {
                cipher.updateAAD(KeyVaultFile.bioAad(file.bioIv))
                block = cipher.doFinal(file.bioCt)
                keyGate.load(UnwrappedKeys.fromBlock(block))
                openedWithPin = false
                Unlock.Opened
            } catch (e: BadPaddingException) {
                Unlock.Mismatch
            } catch (e: GeneralSecurityException) {
                logger.security("Biometric block could not be opened: ${e.javaClass.simpleName}, cause ${e.cause?.javaClass?.name}")
                when (biometricKeyWrap.openFailure(e)) {
                    BiometricOpenFailure.OperationExpired -> Unlock.OperationExpired
                    BiometricOpenFailure.NotAuthenticated -> Unlock.NotAuthenticated
                    BiometricOpenFailure.Unverifiable -> Unlock.Unverifiable
                }
            } finally {
                block?.fill(0)
            }
        }
    }

    // file and cipher plumbing

    /** The decoded vault, or null when there is none or it is unreadable. */
    private fun readOrNull(): VaultFile? = try {
        if (vaultFile.isFile) KeyVaultFile.decode(vaultFile.readBytes()) else null
    } catch (e: IOException) {
        logger.security("Vault unreadable: ${e.javaClass.simpleName}")
        null
    } catch (e: VaultFormatException) {
        logger.security("Vault unreadable: ${e.javaClass.simpleName}")
        null
    }

    /**
     * Like [readOrNull], but a file that cannot be read for a reason other than its format
     * throws, so a transient failure is never taken for a missing or foreign vault. A file of
     * another format reads as none.
     */
    private fun readStrict(): VaultFile? = try {
        if (vaultFile.isFile) KeyVaultFile.decode(vaultFile.readBytes()) else null
    } catch (e: VaultFormatException) {
        logger.security("Vault unreadable: ${e.javaClass.simpleName}")
        null
    }

    /** Temp file, sync, atomic rename, sync of the directory: the old vault or the new one, never a torn one. */
    private fun write(file: VaultFile) {
        val bytes = KeyVaultFile.encode(file)
        val temp = File(vaultFile.parentFile, "$FILE_NAME.tmp")
        vaultFile.parentFile?.mkdirs()
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(temp.toPath(), vaultFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        // The rename is a change to the directory, which reaches the disk only when the directory
        // is synced; without it a power cut can bring the old vault back
        vaultFile.parentFile?.let(syncDirectory)
    }

    /**
     * The PIN block of [keys] under [pin] and [header], with the biometric block of [bio] carried
     * over when it has one. Only a vault that no key exists for yet may take [createKey]: where the
     * Keystore reads a key it holds as missing, creating one replaces it.
     */
    private suspend fun wrapPin(pin: String, initialHeader: VaultHeader, keys: UnwrappedKeys, bio: VaultFile?, createKey: Boolean = true): VaultFile {
        var header = initialHeader
        var keks: VaultKeks? = null
        var block: ByteArray? = null
        try {
            keks = try {
                pinKek.derive(pin, header, createKey)
            } catch (e: UnlockedDeviceBindingRefusedException) {
                // Only a vault being created, which nothing depends on yet, moves to the unbound key here
                if (header.committed || header.kekUnbound) throw e
                logger.security("Keystore refuses the KEK key's unlocked-device binding; the new vault uses the unbound key")
                header = header.withFlags(header.flags or VaultHeader.FLAG_KEK_UNBOUND)
                pinKek.derive(pin, header, createKey)
            } ?: throw GeneralSecurityException("KEK MAC key unavailable")
            block = keys.toBlock()
            val nonce = randomBytes(KeyVaultFile.NONCE_BYTES)
            val ct = seal(keks.pin, nonce, header.aad(), block)
            // The duress slot is random: a new PIN block has no duress PIN, whatever the file had
            return VaultFile(
                header = header,
                pinNonce = nonce,
                pinCt = ct,
                bioIv = bio?.bioIv ?: ByteArray(KeyVaultFile.NONCE_BYTES),
                bioCt = bio?.bioCt ?: ByteArray(KeyVaultFile.CT_BYTES),
                duressNonce = randomBytes(KeyVaultFile.NONCE_BYTES),
                duressCt = randomBytes(KeyVaultFile.CT_BYTES),
                duressMark = randomBytes(KeyVaultFile.MARK_BYTES),
            )
        } finally {
            keks?.zero()
            block?.fill(0)
        }
    }

    private fun VaultFile.withEmptyDuressSlot(): VaultFile = withDuress(randomBytes(KeyVaultFile.NONCE_BYTES), randomBytes(KeyVaultFile.CT_BYTES), randomBytes(KeyVaultFile.MARK_BYTES))

    /**
     * True when [file]'s duress mark is the one [keys] make for its duress slot under [info]: a duress
     * PIN is set ([MARK_INFO]), or the vault's move turned one off ([DROPPED_MARK_INFO]).
     */
    private fun markMatches(file: VaultFile, keys: UnwrappedKeys, info: ByteArray): Boolean {
        val expected = markOf(keys, info, file.duressNonce, file.duressCt)
        try {
            return MessageDigest.isEqual(expected, file.duressMark)
        } finally {
            expected.fill(0)
        }
    }

    /** `HMAC-SHA256(HKDF-SHA256(keys, [info]), nonce || ct)`: the mark of a duress slot. */
    private fun markOf(keys: UnwrappedKeys, info: ByteArray, nonce: ByteArray, ct: ByteArray): ByteArray = hmacUnderKeys(keys, info, nonce + ct)

    /**
     * `HMAC-SHA256(HKDF-SHA256(keys, info "nyx-hidden-code-v1"), salt || code)`: the tag of the
     * secret code that reveals the hidden chats, or null while the [KeyGate] holds no keys (a
     * locked app, or the keys a duress unlock destroyed). The tag cannot be made, or tested,
     * without the data keys.
     *
     * Reads no file and takes no lock: the vault file is not part of the code, so a call neither
     * waits for a write of it nor leaves a trace in it. Logs nothing. The caller compares the tag
     * in constant time and zeroes it.
     */
    override fun hiddenCodeTag(salt: ByteArray, code: ByteArray): ByteArray? {
        var keys: UnwrappedKeys? = null
        try {
            keys = try {
                keyGate.snapshot()
            } catch (e: IllegalStateException) {
                // The gate holds no keys
                return null
            }
            return hmacUnderKeys(keys, HIDDEN_CODE_INFO, salt + code)
        } finally {
            keys?.zero()
        }
    }

    /** `HMAC-SHA256(HKDF-SHA256(keys, [info]), data)`, the key and the key block zeroed before it returns. */
    private fun hmacUnderKeys(keys: UnwrappedKeys, info: ByteArray, data: ByteArray): ByteArray {
        var block: ByteArray? = null
        var derived: ByteArray? = null
        try {
            block = keys.toBlock()
            derived = Hkdf.computeHkdf("HmacSha256", block, ByteArray(0), info, MARK_KEY_BYTES)
            return Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(derived, "HmacSHA256"))
                doFinal(data)
            }
        } finally {
            block?.fill(0)
            derived?.fill(0)
        }
    }

    private fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray = aes(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plain)

    private fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray = aes(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(sealed)

    private fun aes(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        updateAAD(aad)
    }

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    private fun deleteStrayStores() {
        strayStores().forEach { file -> if (file.exists() && !file.delete()) logger.security("A leftover store could not be deleted") }
    }
}

private fun nowMs(): Long = System.nanoTime() / 1_000_000
