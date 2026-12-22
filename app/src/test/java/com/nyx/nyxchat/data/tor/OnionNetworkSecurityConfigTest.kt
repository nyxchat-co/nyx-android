package com.nyx.nyxchat.data.tor

import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * The network security config the build ships (`generateNetworkSecurityConfig`): cleartext stays off
 * for the whole app, and the only exception is a domain-config of exactly the baked onion hosts
 * (`MEDIATOR_ONION_HOSTS`), which only [TorHttp] dials. Read from the resource the APK carries, so a
 * build with no onion host (the default) and one with hosts (`-PMEDIATOR_ONION_HOSTS=...`) are both
 * held to it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OnionNetworkSecurityConfigTest {

    private class Parsed(
        val baseCleartext: String?,
        val cleartextDomains: List<String>,
        val subdomainFlags: List<String?>,
        val domainConfigs: Int,
    )

    private fun parse(): Parsed {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val xml = context.resources.getXml(R.xml.network_security_config)
        var baseCleartext: String? = null
        val domains = mutableListOf<String>()
        val flags = mutableListOf<String?>()
        var configs = 0
        var inCleartextConfig = false
        var inDomain = false
        var event = xml.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (xml.name) {
                    "base-config" -> baseCleartext = xml.getAttributeValue(null, "cleartextTrafficPermitted")
                    "domain-config" -> {
                        configs++
                        inCleartextConfig = xml.getAttributeValue(null, "cleartextTrafficPermitted") == "true"
                    }
                    "domain" -> {
                        inDomain = true
                        flags += xml.getAttributeValue(null, "includeSubdomains")
                    }
                }
                XmlPullParser.TEXT -> if (inDomain && inCleartextConfig) domains += xml.text.trim()
                XmlPullParser.END_TAG -> when (xml.name) {
                    "domain" -> inDomain = false
                    "domain-config" -> inCleartextConfig = false
                }
            }
            event = xml.next()
        }
        return Parsed(baseCleartext, domains, flags, configs)
    }

    @Test
    fun `cleartext stays off for the whole app`() {
        assertEquals("false", parse().baseCleartext)
    }

    @Test
    fun `the cleartext exceptions are exactly the baked onion hosts, no more, no subdomains`() {
        val parsed = parse()

        assertEquals(OnionHosts.parse(BuildConfig.MEDIATOR_ONION_HOSTS).hosts, parsed.cleartextDomains)
        assertTrue("a domain allows its subdomains: ${parsed.subdomainFlags}", parsed.subdomainFlags.all { it == "false" })
        assertEquals("there is a domain-config besides the onion one", if (parsed.cleartextDomains.isEmpty()) 0 else 1, parsed.domainConfigs)
    }

    @Test
    fun `no exception names a host that is not an onion address`() {
        assertTrue(parse().cleartextDomains.all { OnionHosts.isOnionName(it) })
        assertFalse(parse().cleartextDomains.any { it.startsWith("*") || it == "onion" })
    }
}
