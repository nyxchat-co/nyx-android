package com.nyx.nyxchat.data.linkpreview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadTagScannerTest {

    @Test
    fun `reads the title, description and image from og tags first`() {
        val meta = HeadTagScanner.scan(
            """<html><head><title>Plain</title>
            <meta name="description" content="plain desc">
            <meta name="twitter:title" content="Tw">
            <meta property="og:title" content="OG title">
            <meta property="og:description" content="OG desc">
            <meta property="og:image" content="https://example.org/i.jpg">
            <meta name="twitter:image" content="https://example.org/t.jpg"></head><body>x</body></html>""",
        )

        assertEquals("OG title", meta.title)
        assertEquals("OG desc", meta.description)
        assertEquals("https://example.org/i.jpg", meta.image)
    }

    @Test
    fun `falls back to twitter and then to the plain title and description`() {
        val twitter = HeadTagScanner.scan("""<head><meta name="twitter:title" content="Tw"><title>Plain</title></head>""")
        val plain = HeadTagScanner.scan("""<head><title> Plain  title </title><meta name="description" content="d"></head>""")

        assertEquals("Tw", twitter.title)
        assertEquals("Plain title", plain.title)
        assertEquals("d", plain.description)
    }

    @Test
    fun `reads unquoted and single-quoted attributes`() {
        val meta = HeadTagScanner.scan("<head><meta property=og:title content=Hello><meta property='og:description' content='It''s'></head>")

        assertEquals("Hello", meta.title)
    }

    @Test
    fun `works without a closing head, stopping at body`() {
        val meta = HeadTagScanner.scan("""<html><meta property="og:title" content="T"><body><meta property="og:description" content="late">""")

        assertEquals("T", meta.title)
        assertNull(meta.description)
    }

    @Test
    fun `ignores a meta tag inside a script or a comment`() {
        val meta = HeadTagScanner.scan(
            """<head><script>var s = '<meta property="og:title" content="Evil">';</script>
            <!-- <meta property="og:title" content="Commented"> --><title>Real</title></head>""",
        )

        assertEquals("Real", meta.title)
    }

    @Test
    fun `decodes named and numeric entities and leaves unknown ones alone`() {
        val meta = HeadTagScanner.scan("""<head><meta property="og:title" content="A &amp; B &#33; &#x41; &nosuch; &lt;"></head>""")

        assertEquals("A & B ! A &nosuch; <", meta.title)
    }

    @Test
    fun `an ampersand with no semicolon in reach is kept and costs no scan to the end`() {
        val noEnd = "&" + "a".repeat(100_000)
        val start = System.nanoTime()
        val decoded = HeadTagScanner.decodeEntities(noEnd)

        assertEquals(noEnd, decoded)
        assertTrue("took too long", System.nanoTime() - start < 2_000_000_000L)
    }

    @Test
    fun `strips control and bidi characters`() {
        val meta = HeadTagScanner.scan("<head><title>a\u0007b‮c⁦d</title></head>")

        assertEquals("abcd", meta.title)
    }

    @Test
    fun `cuts to the title and description limits`() {
        val meta = HeadTagScanner.scan("""<head><title>${"t".repeat(900)}</title><meta name="description" content="${"d".repeat(900)}"></head>""")

        assertEquals(200, meta.title?.length)
        assertEquals(300, meta.description?.length)
    }

    @Test
    fun `a long run of unclosed tags is linear`() {
        val hostile = "<head>" + "<meta ".repeat(60_000) + "<a ".repeat(60_000) + "<!--".repeat(20_000)
        val start = System.nanoTime()
        HeadTagScanner.scan(hostile)
        HeadTagScanner.scan("<head>" + "<meta content=\"".repeat(60_000))
        HeadTagScanner.scan("<head><title>" + "&".repeat(300_000))

        assertTrue("took too long", System.nanoTime() - start < 5_000_000_000L)
    }

    @Test
    fun `sniffs the charset from the meta tag`() {
        assertEquals("windows-1251", HeadTagScanner.sniffCharset("""<meta charset="windows-1251">""".toByteArray()))
        assertEquals("iso-8859-2", HeadTagScanner.sniffCharset("""<meta http-equiv="Content-Type" content="text/html; charset=iso-8859-2">""".toByteArray()))
        assertNull(HeadTagScanner.sniffCharset("<html>".toByteArray()))
    }
}
