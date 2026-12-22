package com.nyx.nyxchat.data.attachments.transfer

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [BlobUrlPolicy]: the only URLs the app follows for a blob (`docs/protocols/attachments.md`, "Mediator control frames and transport"). The
 * relay is the only transport: a grant names a handle, which is resolved against the pinned
 * mediator origin, and no other origin is followed.
 */
class BlobUrlPolicyTest {

    private companion object {
        const val MEDIATOR = "https://mediator.nyxchat.co"
        const val HANDLE = "Zq3k_9LmNoPqRsTuVwXy12"
    }

    private val policy = BlobUrlPolicy(MEDIATOR)

    // relay

    @Test
    fun `should read the handle of a relay grant only from the exact relay path`() {
        assertEquals(HANDLE, BlobUrlPolicy.relayHandleOf("/blob/v1/$HANDLE"))
        listOf(
            "https://evil.example/blob/v1/$HANDLE",
            "$MEDIATOR/blob/v1/$HANDLE",
            "//evil.example/blob/v1/$HANDLE",
            "/blob/v1/$HANDLE/",
            "/blob/v1/$HANDLE?x=1",
            "/blob/v1/$HANDLE#x",
            "/blob/v1/${HANDLE}A",
            "/blob/v1/${HANDLE.drop(1)}",
            "/blob/v1/${HANDLE.dropLast(1)}+",
            "/blob/v1/${HANDLE.dropLast(1)}=",
            "/blob/v2/$HANDLE",
            "blob/v1/$HANDLE",
            " /blob/v1/$HANDLE",
            "/blob/v1/$HANDLE\n",
        ).forEach { url -> assertNull(url, BlobUrlPolicy.relayHandleOf(url)) }
    }

    @Test
    fun `should build the relay URL on the pinned mediator origin from a checked handle`() {
        assertEquals("$MEDIATOR/blob/v1/$HANDLE", policy.relayUrl(HANDLE).toString())
        listOf("", "short", "$HANDLE/x".take(22).replace('_', '/'), "..%2F..%2Forgs%2Fevil_x", "Zq3k_9LmNoPqRsTuVwXy1\u0000").forEach { handle ->
            assertNull(handle, policy.relayUrl(handle))
        }
    }

    @Test
    fun `should give no relay URL without an HTTPS mediator origin`() {
        assertNull(BlobUrlPolicy(mediatorOrigin = null).relayUrl(HANDLE))
        assertNull(BlobUrlPolicy("http://10.0.2.2:8080").relayUrl(HANDLE))
    }

    // the allowlist

    @Test
    fun `should allow requests to the mediator origin only, by scheme, host and port`() {
        assertTrue(policy.isAllowedOrigin("$MEDIATOR/blob/v1/$HANDLE".toHttpUrl()))

        listOf(
            "https://storage.googleapis.com/upload/storage/v1/b/nyx-blobs/o",
            "https://storage.googleapis.com/nyx-blobs/b/0m2JeFP9JgrI1NtrYYWwSg",
            "https://evil.example/x",
            "https://www.googleapis.com/x",
            "http://mediator.nyxchat.co/blob/v1/$HANDLE",
            "https://mediator.nyxchat.co:444/blob/v1/$HANDLE",
            "https://other.nyxchat.co/blob/v1/$HANDLE",
        ).forEach { url -> assertFalse(url, policy.isAllowedOrigin(url.toHttpUrl())) }
        assertFalse(BlobUrlPolicy(mediatorOrigin = null).isAllowedOrigin("$MEDIATOR/x".toHttpUrl()))
    }

    @Test
    fun `should carry no Google storage origin or URL builder`() {
        val members = BlobUrlPolicy::class.java.declaredMethods.map { it.name } + BlobUrlPolicy.Companion::class.java.declaredMethods.map { it.name }
        assertTrue(members.toString(), members.none { it.contains("gcs", ignoreCase = true) })
        assertTrue(BlobUrlPolicy::class.java.declaredFields.none { it.name.contains("GCS", ignoreCase = true) })
    }
}
