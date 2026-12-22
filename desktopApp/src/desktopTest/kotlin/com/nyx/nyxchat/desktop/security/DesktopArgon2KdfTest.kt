package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.domain.crypto.Argon2Params
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class DesktopArgon2KdfTest {
    private val kdf = DesktopArgon2Kdf(Dispatchers.Unconfined)
    private val params = Argon2Params(memoryKib = 64, iterations = 2, parallelism = 1)
    private val salt = ByteArray(16) { it.toByte() }

    @Test
    fun `the same secret and salt give the same 32 bytes`() = runBlocking {
        val first = kdf.derive("123456".toByteArray(), salt, params)

        assertEquals(32, first.size)
        assertContentEquals(first, kdf.derive("123456".toByteArray(), salt, params))
    }

    @Test
    fun `another secret, salt or cost gives another key`() = runBlocking {
        val base = kdf.derive("123456".toByteArray(), salt, params).toList()

        assertNotEquals(base, kdf.derive("123457".toByteArray(), salt, params).toList())
        assertNotEquals(base, kdf.derive("123456".toByteArray(), ByteArray(16) { 1 }, params).toList())
        assertNotEquals(base, kdf.derive("123456".toByteArray(), salt, params.copy(iterations = 3)).toList())
    }
}
