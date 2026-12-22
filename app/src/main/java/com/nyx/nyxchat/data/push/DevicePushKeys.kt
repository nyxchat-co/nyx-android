package com.nyx.nyxchat.data.push

import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a device push key lives: two Android Keystore aliases that take turns
 * (`docs/protocols/push.md`, "Registration"). The current slot holds the key the mediator seals wakes under;
 * the other one holds the key of the registration in flight, until its ACK makes it current.
 *
 * @property wire how the push state records the slot
 */
enum class DevicePushKeySlot(val alias: String, val wire: String) {
    A("nyx_device_push_key_a", "a"),
    B("nyx_device_push_key_b", "b"),
    ;

    /** The slot that is not this one. */
    val other: DevicePushKeySlot
        get() = if (this == A) B else A

    companion object {
        /** The slot recorded as [wire], or null for none. */
        fun fromWire(wire: String?): DevicePushKeySlot? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * The device push keys (`docs/protocols/push.md`, "Registration"): 32 random bytes per registration
 * attempt, imported into the Android Keystore for decryption only, sent once in `push-register`,
 * and dropped from memory by the caller after that. They open a wake's `p` and nothing else; they
 * are neither Navia nor SQLCipher keys, so opening a wake needs no PIN and leaves the KeyGate closed
 * (R1). Every call blocks on the Keystore.
 */
@Singleton
class DevicePushKeys internal constructor(
    private val keystore: PushKeystore,
    private val random: SecureRandom,
) {
    @Inject
    constructor(keystore: PushKeystore) : this(keystore, SecureRandom())

    private companion object {
        const val KEY_LENGTH = 32
    }

    /**
     * A fresh device push key in [slot], replacing whatever was there. Returns its raw bytes for the
     * one frame that carries them; the caller zeroes them once it has built that frame.
     */
    fun create(slot: DevicePushKeySlot): ByteArray {
        val key = ByteArray(KEY_LENGTH).also(random::nextBytes)
        try {
            keystore.importDeviceKey(slot.alias, key)
        } catch (e: Exception) {
            key.fill(0)
            throw e
        }
        return key
    }

    /**
     * The plaintext of [envelope] under the key in [current], then under the other slot's; with no
     * current slot, under A, then B. Null when it opens under neither. A slot whose key cannot be
     * read counts as one it does not open under, so the other slot is still tried; never throws.
     */
    internal fun open(current: DevicePushKeySlot?, envelope: WakePayload.Envelope.Sealed): ByteArray? {
        val order = current?.let { listOf(it, it.other) } ?: DevicePushKeySlot.entries
        for (slot in order) {
            val plaintext = try {
                keystore.openWithDeviceKey(slot.alias, envelope.nonce, envelope.ciphertext, WakePayload.AAD)
            } catch (e: Exception) {
                null
            }
            plaintext?.let { return it }
        }
        return null
    }

    /** Deletes the key in [slot]. */
    fun delete(slot: DevicePushKeySlot) = keystore.deleteDeviceKey(slot.alias)

    /** Deletes the keys in both slots. */
    fun deleteAll() = DevicePushKeySlot.entries.forEach(::delete)
}
