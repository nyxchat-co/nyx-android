package com.nyx.nyxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric supplies `android.util.Patterns`. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkDetectorTest {

    @Test
    fun `finds an https link and its range`() {
        val text = "see https://example.org/a now"

        val link = LinkDetector.links(text).single()

        assertEquals("https://example.org/a", text.substring(link.start, link.end))
        assertEquals("https://example.org/a", link.url)
    }

    @Test
    fun `trims trailing punctuation and an unmatched closing bracket`() {
        assertEquals("https://example.org/a", LinkDetector.links("(see https://example.org/a).").single().url)
        assertEquals("https://example.org/a", LinkDetector.links("is it https://example.org/a?").single().url)
        assertEquals("https://example.org/wiki/A_(b)", LinkDetector.links("https://example.org/wiki/A_(b)").single().url)
    }

    @Test
    fun `a bare domain is a link opened over https`() {
        val link = LinkDetector.links("go to example.org today").single()

        assertEquals("https://example.org", link.url)
        assertEquals("example.org", link.shown)
    }

    @Test
    fun `an email address is not a link`() {
        assertTrue(LinkDetector.links("write to me@example.org").isEmpty())
    }

    @Test
    fun `firstHttpsUrl wants the scheme spelled out`() {
        assertEquals("https://example.org/a", LinkDetector.firstHttpsUrl("x https://example.org/a y example.com"))
        assertNull(LinkDetector.firstHttpsUrl("only example.org here"))
        assertNull(LinkDetector.firstHttpsUrl("http://example.org/a"))
    }

    @Test
    fun `hostOf and hostRange name the host`() {
        val url = "https://user@Example.org:8443/a"

        assertEquals("Example.org", LinkDetector.hostOf(url).substringBefore(':'))
        assertEquals("example.org", LinkDetector.hostOf("https://example.org/a"))
    }

    @Test
    fun `a backslash ends the authority, so the host is the one a browser reaches`() {
        assertEquals("evil.com", LinkDetector.hostOf("https://evil.com\\@bank.com"))
        assertEquals("evil.com", LinkDetector.hostOf("https://evil.com\\bank.com/x"))
    }

    @Test
    fun `user info is not the host`() {
        assertEquals("evil.example", LinkDetector.hostOf("https://bank.com@evil.example/x"))
        assertEquals("example.org", LinkDetector.hostOf("https://example.org:8443/x"))
    }

    @Test
    fun `a host with non-ASCII characters is shown in punycode`() {
        // The first letter is Cyrillic small a, not Latin
        val lookAlike = "https://\u0430pple.com/login"

        assertEquals("xn--pple-43d.com", LinkDetector.hostOf(lookAlike))
        val (shown, host) = LinkDetector.displayUrl(lookAlike)
        assertEquals("https://xn--pple-43d.com/login", shown)
        assertEquals("xn--pple-43d.com", shown.substring(host))
        assertEquals("https://example.org/a" to 8..18, LinkDetector.displayUrl("https://example.org/a").let { it.first to it.second.first..it.second.last })
    }

    @Test
    fun `text with no links gives none`() {
        assertTrue(LinkDetector.links("hello there").isEmpty())
        assertTrue(LinkDetector.links("").isEmpty())
    }
}
