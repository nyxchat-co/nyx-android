package com.nyx.nyxchat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.w3c.dom.Element

/** The foss flavour ships no Google: nothing in its merged manifest, and no Google class on its classpath. */
class FossMergedManifestTest {

    private val manifest: Element by lazy { parseMergedManifest() }

    @Test
    fun `no component, permission, library or meta-data of Google is merged in`() {
        val names = (COMPONENT_TAGS + NAMED_TAGS).flatMap { manifest.elements(it) }.map { it.androidName() }

        assertEquals(
            "Google entries in the foss manifest",
            emptyList<String>(),
            names.filter { name -> GOOGLE_PREFIXES.any { name.startsWith(it) } || name.startsWith("firebase_") },
        )
    }

    @Test
    fun `no Google class is on the classpath`() {
        GOOGLE_CLASSES.forEach { name ->
            assertThrows("$name is on the classpath", ClassNotFoundException::class.java) {
                Class.forName(name, false, javaClass.classLoader)
            }
        }
    }

    private companion object {
        val COMPONENT_TAGS = listOf("activity", "activity-alias", "service", "receiver", "provider")
        val NAMED_TAGS = listOf("uses-permission", "uses-permission-sdk-23", "uses-library", "meta-data", "package", "action")

        val GOOGLE_PREFIXES = listOf(
            "com.google.firebase",
            "com.google.android.gms",
            "com.google.android.c2dm",
            "com.google.android.datatransport",
            "com.google.android.play",
            "com.google.android.finsky",
            "com.android.vending",
            "com.android.billingclient",
        )

        val GOOGLE_CLASSES = listOf(
            "com.google.firebase.messaging.FirebaseMessaging",
            "com.google.android.gms.common.GoogleApiAvailability",
            "com.android.billingclient.api.BillingClient",
            "com.google.android.play.core.appupdate.AppUpdateManager",
        )
    }
}
