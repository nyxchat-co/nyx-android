package com.nyx.nyxchat.domain.auth

/**
 * The two data keys the vault wraps: the SQLCipher passphrase and the Navia store seed, 32 bytes
 * each. The holder owns the arrays and [zero]s them; everything that needs one takes a copy.
 */
class UnwrappedKeys(
    private val dbPassphrase: ByteArray,
    private val naviaSeed: ByteArray,
) {
    init {
        require(dbPassphrase.size == KEY_BYTES && naviaSeed.size == KEY_BYTES) { "Keys are $KEY_BYTES bytes each" }
    }

    fun dbPassphrase(): ByteArray = dbPassphrase.copyOf()

    fun naviaSeed(): ByteArray = naviaSeed.copyOf()

    /** A new instance over copies of both arrays. */
    fun copy(): UnwrappedKeys = UnwrappedKeys(dbPassphrase.copyOf(), naviaSeed.copyOf())

    /** Both keys as one 64-byte block, `dbPassphrase || naviaSeed`; the caller zeroes it. */
    fun toBlock(): ByteArray = dbPassphrase + naviaSeed

    /** True when both arrays are all zero. */
    val isZero: Boolean
        get() = dbPassphrase.all { it == 0.toByte() } && naviaSeed.all { it == 0.toByte() }

    fun zero() {
        dbPassphrase.fill(0)
        naviaSeed.fill(0)
    }

    override fun toString(): String = "UnwrappedKeys([REDACTED])"

    companion object {
        const val KEY_BYTES = 32
        const val BLOCK_BYTES = KEY_BYTES * 2

        /** The keys held in a 64-byte [block]; the block is not zeroed. */
        fun fromBlock(block: ByteArray): UnwrappedKeys {
            require(block.size == BLOCK_BYTES) { "Key block is $BLOCK_BYTES bytes" }
            return UnwrappedKeys(block.copyOfRange(0, KEY_BYTES), block.copyOfRange(KEY_BYTES, BLOCK_BYTES))
        }
    }
}
