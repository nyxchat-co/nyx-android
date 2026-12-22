package com.nyx.nyxchat.domain.version.model

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateChannelTest {

    @Test
    fun `should tell the channel from the installer package`() {
        val table = listOf(
            "com.android.vending" to UpdateChannel.Play,
            "org.fdroid.fdroid" to UpdateChannel.Store("org.fdroid.fdroid"),
            "com.sec.android.app.samsungapps" to UpdateChannel.Store("com.sec.android.app.samsungapps"),
            "com.google.android.packageinstaller" to UpdateChannel.Sideload,
            "com.android.packageinstaller" to UpdateChannel.Sideload,
            "com.android.shell" to UpdateChannel.Sideload,
            "" to UpdateChannel.Sideload,
            null to UpdateChannel.Sideload,
        )
        table.forEach { (installer, expected) -> assertEquals("$installer", expected, UpdateChannel.of(installer)) }
    }
}
