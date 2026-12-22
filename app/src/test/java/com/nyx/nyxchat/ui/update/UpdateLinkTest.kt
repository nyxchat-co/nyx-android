package com.nyx.nyxchat.ui.update

import com.nyx.nyxchat.domain.version.model.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateLinkTest {

    @Test
    fun `should point each channel at its own update`() {
        val table = listOf(
            Triple(UpdateChannel.Play, "de", UpdateTarget("https://play.google.com/store/apps/details?id=com.nyx.nyxchat")),
            Triple(UpdateChannel.Store("org.fdroid.fdroid"), "de", UpdateTarget("market://details?id=com.nyx.nyxchat", "org.fdroid.fdroid")),
            Triple(UpdateChannel.Sideload, "de", UpdateTarget("https://nyxchat.co/de/download/")),
            Triple(UpdateChannel.Sideload, "sr", UpdateTarget("https://nyxchat.co/sr/download/")),
            Triple(UpdateChannel.Sideload, "ZH", UpdateTarget("https://nyxchat.co/zh/download/")),
            Triple(UpdateChannel.Sideload, "nl", UpdateTarget("https://nyxchat.co/en/download/")),
            Triple(UpdateChannel.Sideload, null, UpdateTarget("https://nyxchat.co/en/download/")),
        )
        table.forEach { (channel, language, expected) ->
            assertEquals("$channel $language", expected, channel.target(language, "com.nyx.nyxchat"))
        }
    }

    @Test
    fun `should send a sideloaded build to the listing the build names`() {
        val target = UpdateChannel.Sideload.target("de", "com.nyx.nyxchat", sideloadListing = "https://example.org/nyx/")

        assertEquals(UpdateTarget("https://example.org/nyx/"), target)
    }

    @Test
    fun `should know exactly the languages the site has`() {
        val site = listOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
        site.forEach { assertEquals(it, siteLanguageOf(it)) }
        listOf("nl", "hi", "", "und").forEach { assertEquals(it, "en", siteLanguageOf(it)) }
    }
}
