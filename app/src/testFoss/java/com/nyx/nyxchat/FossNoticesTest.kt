package com.nyx.nyxchat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Licences screen of the foss APK lists no Google library, and still lists the rest. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class FossNoticesTest {

    @Test
    fun `the notices in the APK have no Google library but keep the rest`() {
        val notices = ApplicationProvider.getApplicationContext<Context>().assets
            .open("THIRD_PARTY_NOTICES.md").bufferedReader().use { it.readText() }

        val rows = notices.lines().filter { it.startsWith("| ") }
        assertEquals(emptyList<String>(), rows.filter { row -> GOOGLE_ROWS.any { row.startsWith("| $it") } })
        assertTrue(rows.any { it.startsWith("| androidx.activity:activity ") })
        assertTrue("sections after the Android libraries are kept", notices.contains("## SQLCipher for Android"))
        assertTrue("the Go modules' licence texts are kept", notices.contains("## Licence texts of the Go modules"))
    }

    private companion object {
        val GOOGLE_ROWS = listOf(
            "com.google.firebase:",
            "com.google.android.gms:",
            "com.google.android.play:",
            "com.google.android.datatransport:",
            "com.android.billingclient:",
            "org.jetbrains.kotlinx:kotlinx-coroutines-play-services ",
        )
    }
}
