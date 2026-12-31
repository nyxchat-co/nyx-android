package com.nyx.nyxchat.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class PlatformNameTest {

    @Test
    fun `a linked device's platform is named, not shown as its code`() {
        val cases = listOf(
            "android" to "Android",
            "ios" to "iOS",
            "macos" to "macOS",
            "windows" to "Windows",
            "linux" to "Linux",
            "desktop" to "Računar",
            "watch" to "watch",
        )

        cases.forEach { (code, name) -> assertEquals(code, name, platformName(code, computer = "Računar")) }
    }
}
