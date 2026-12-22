package com.nyx.nyxchat.data.linkpreview

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a link preview may start and be redirected to: https, 443, a named host. */
class LinkUrlPolicyTest {

    private val policy = LinkUrlPolicy()

    private fun allows(url: String) = policy.allows(url.toHttpUrl())

    @Test
    fun `allows an https host on 443`() {
        assertTrue(allows("https://example.org/a?b=c"))
        assertTrue(allows("https://sub.example.co.uk:443/"))
    }

    @Test
    fun `refuses http, another port and user info`() {
        assertFalse(allows("http://example.org/"))
        assertFalse(allows("https://example.org:8443/"))
        assertFalse(allows("https://user@example.org/"))
        assertFalse(allows("https://user:pw@example.org/"))
    }

    @Test
    fun `refuses every spelling of an address`() {
        listOf(
            "https://127.0.0.1/", "https://2130706433/", "https://0x7f.1/", "https://0177.0.0.1/", "https://10.0.0.1/",
            "https://[::1]/", "https://[2001:db8::1]/", "https://[::ffff:127.0.0.1]/", "https://8.8.8.8/",
        ).forEach { assertFalse("$it should be refused", allows(it)) }
    }

    @Test
    fun `refuses a name with no dot`() {
        assertFalse(allows("https://localhost/"))
        assertFalse(allows("https://intranet/"))
    }

    @Test
    fun `a name with a trailing dot is a name, and the resolver still checks where it goes`() {
        // OkHttp keeps the root label, so the last label is empty: refused, a spelling no link needs
        assertFalse(allows("https://example.org./"))
    }
}
