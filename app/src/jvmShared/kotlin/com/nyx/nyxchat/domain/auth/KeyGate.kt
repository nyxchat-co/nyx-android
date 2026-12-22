package com.nyx.nyxchat.domain.auth

import com.nyx.nyxchat.utils.logging.Logger
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The process-wide holder of the two data keys, and the gate in front of them: the SQLCipher
 * passphrase and the Navia store seed (`docs/protocols/push.md`, "What a woken app does"). A PIN or a biometric unlock
 * [load]s them from the key vault, [open] lets the session use them, and [close] zeroes them when
 * the session closes, both in [AuthenticationStateManager]. A process the user has not unlocked
 * therefore holds no key at all, whatever started it: a closed gate holds nothing.
 *
 * The two places that read a key or open a store check the gate first ([requireOpen]):
 * - [Site.DATABASE_PASSPHRASE]: [dbPassphrase], which `DatabaseEncryptionHelper` calls;
 * - [Site.NAVIA_OPEN]: [naviaSeed], and `NaviaManager`'s open, before it constructs the native
 *   interface.
 *
 * A refusal is a [KeyGateClosedException] in every build, logged first as one fixed line at error
 * level, which release builds keep. A debug build therefore fails the same way a release build
 * does, and shows it in the log and in the counters. The refusal is never an [Error]: a message
 * handler that outlasts the session close's wait for it, and then needs the Navia the close has
 * shut, meets the gate legitimately (see `WebSocketManager`), and an Error there would end the
 * process. A refusal never hands back a value either, since an empty passphrase would have
 * SQLCipher open the file unencrypted.
 *
 * The getters hand out copies and the caller zeroes them. What a copy was handed to is not the
 * gate's to take back: an open Navia stays usable until the session close shuts it, and the
 * database keeps what its open helper holds (`SessionOpenHelper` drops it at the lock).
 *
 * Every check and every refusal is counted per site, in every build, so a test can tell that a
 * path read nothing ([checkCount], [refusalCount]). Safe from any thread.
 */
@Singleton
class KeyGate
@Inject
constructor() {
    private companion object {
        const val TAG = "KeyGate"
    }

    /** Where a key is read or a store opened. */
    enum class Site { DATABASE_PASSPHRASE, NAVIA_OPEN }

    @Volatile
    private var open = false

    private var keys: UnwrappedKeys? = null

    private val checks = Site.entries.associateWith { AtomicInteger() }
    private val refusals = Site.entries.associateWith { AtomicInteger() }

    /** True from a PIN until the session closes. */
    val isOpen: Boolean
        get() = open

    /**
     * True when no key is held: nothing loaded, or the keys zeroed by [close]. For tests of the
     * lock's promise that a closed gate holds nothing.
     */
    @get:Synchronized
    val isCleared: Boolean
        get() = keys == null

    /**
     * Stores [keys], replacing and zeroing any held before. Does not open the gate. The gate owns
     * the arrays from here on and zeroes them at [close]; the caller keeps no reference.
     */
    @Synchronized
    fun load(keys: UnwrappedKeys) {
        val previous = this.keys
        this.keys = keys
        if (previous !== keys) previous?.zero()
    }

    /**
     * Opens the gate. Called at a PIN, before the session turns authenticated. Idempotent.
     *
     * @throws IllegalStateException when no keys are loaded
     */
    @Synchronized
    fun open() {
        check(keys != null) { "KeyGate opened with no keys" }
        open = true
    }

    /**
     * Closes the gate and zeroes the keys it holds. Called when the session closes, before the
     * socket and Navia are shut.
     */
    @Synchronized
    fun close() {
        open = false
        keys?.zero()
        keys = null
    }

    /**
     * A copy of the SQLCipher passphrase; the caller zeroes it.
     *
     * @throws KeyGateClosedException when the gate is closed
     */
    @Synchronized
    fun dbPassphrase(): ByteArray {
        requireOpen(Site.DATABASE_PASSPHRASE)
        return checkNotNull(keys).dbPassphrase()
    }

    /**
     * A copy of the Navia store seed; the caller zeroes it.
     *
     * @throws KeyGateClosedException when the gate is closed
     */
    @Synchronized
    fun naviaSeed(): ByteArray {
        requireOpen(Site.NAVIA_OPEN)
        return checkNotNull(keys).naviaSeed()
    }

    /**
     * A copy of both keys as one block, for the vault to wrap; the caller zeroes it. Not behind a
     * site: only the vault asks, after a PIN has loaded the keys, and it refuses when none is held.
     *
     * @throws IllegalStateException when no keys are held
     */
    @Synchronized
    fun snapshot(): UnwrappedKeys = checkNotNull(keys) { "KeyGate holds no keys" }.copy()

    /** True when keys are held, open or not; the vault's re-wrap reads this. */
    @get:Synchronized
    val holdsKeys: Boolean
        get() = keys != null

    /**
     * Returns when the gate is open. When it is closed, logs one fixed line naming [site] and
     * throws [KeyGateClosedException]. Each call is counted for [site], and each refusal as well.
     *
     * @throws KeyGateClosedException when the gate is closed
     */
    fun requireOpen(site: Site) {
        checks.getValue(site).incrementAndGet()
        if (open) return
        refusals.getValue(site).incrementAndGet()
        Logger.e(TAG, "Key gate closed - ${site.name} refused")
        throw KeyGateClosedException(site)
    }

    /** How many times [requireOpen] was called for [site] in this process, refusals included. */
    fun checkCount(site: Site): Int = checks.getValue(site).get()

    /** How many times [requireOpen] refused [site] in this process. */
    fun refusalCount(site: Site): Int = refusals.getValue(site).get()

    /** How many times [requireOpen] refused, at any site, in this process. */
    fun refusalCount(): Int = refusals.values.sumOf { it.get() }
}
