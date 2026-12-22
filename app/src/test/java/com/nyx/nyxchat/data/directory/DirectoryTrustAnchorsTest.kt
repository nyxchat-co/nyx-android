package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class DirectoryTrustAnchorsTest {

    private val production = setOf("nyx-dir-prod-2026a", "nyx-dir-prod-2026b")

    @Test
    fun `should trust the two production keys, and the development key in debug builds only`() {
        val expected = if (BuildConfig.DEBUG) production + "nyx-dir-dev-2026" else production

        assertEquals(expected, DirectoryTrustAnchors.knownKeyIds())
    }

    @Test
    fun `should decode every pinned key to 32 bytes`() {
        DirectoryTrustAnchors.knownKeyIds().forEach { keyId ->
            assertEquals(keyId, 32, DirectoryTrustAnchors.publicKeyFor(keyId)?.size)
        }
    }
}
