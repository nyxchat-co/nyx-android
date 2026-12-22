package com.nyx.nyxchat.designexport

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = ExportApplication::class, qualifiers = "w412dp-h915dp-night-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneExportDarkTest {
    @Test
    fun render() {
        assumeTrue("design export runs only with NYX_EXPORT_DIR set", System.getenv("NYX_EXPORT_DIR") != null)
        val saved = renderAll(phoneShots, dark = true)
        assertTrue("saved $saved of ${phoneShots.size}", saved == phoneShots.size)
    }
}
