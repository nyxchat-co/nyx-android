package com.nyx.nyxchat.domain.devices

/** A closing that is its DID's name, for tests that need no key. */
class FakeCloser(private val unsigned: Set<String> = emptySet()) : Closer {

    override suspend fun sign(did: String): ByteArray? = if (did in unsigned) null else of(did)

    override suspend fun owner(closing: ByteArray): String? = closing.decodeToString().takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)

    companion object {
        private const val PREFIX = "closing:"

        fun of(did: String): ByteArray = (PREFIX + did).encodeToByteArray()
    }
}
