package com.nyx.nyxchat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SitePageLinkTest {

    @Test
    fun `should build the site address of each page in the given language`() {
        assertEquals("https://nyxchat.co/de/terms/", sitePageUrl("de", "terms"))
        assertEquals("https://nyxchat.co/sr/privacy/", sitePageUrl("sr", "privacy"))
        assertEquals("https://nyxchat.co/fr/activation-code/", sitePageUrl("fr", "activation-code"))
    }

    @Test
    fun `should name the matching site language in every translated resource folder`() {
        val res = File("src/main/res")
        val pattern = Regex("""name="site_language">([^<]+)<""")
        val folders = res.listFiles { f -> f.name == "values" || File(f, "strings.xml").exists() && f.name.startsWith("values-") && f.name.length == 9 }!!

        val languages = folders.associate { dir ->
            val code = pattern.find(File(dir, "strings.xml").readText())?.groupValues?.get(1)
            dir.name.removePrefix("values").removePrefix("-").ifEmpty { "en" } to code
        }

        // The site has no Arabic or Persian pages yet, so those folders point at the English ones.
        val withoutSitePages = setOf("ar", "fa")
        languages.forEach { (folder, code) -> assertEquals(folder, if (folder in withoutSitePages) "en" else folder, code) }
        assertEquals(setOf("en", "de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh") + withoutSitePages, languages.keys)
    }
}
