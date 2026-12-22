package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The frost a glass element finds: a scene gives it one, a backdrop and a still take it away. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GlassSceneTest {

    @Test
    fun `should give the glass in a scene its blur and take it away inside the backdrop`() {
        var outside: GlassHaze? = null
        var inside: GlassHaze? = null
        var beside: GlassHaze? = null
        ComposeSemanticsHost {
            MyApplicationTheme {
                GlassScene {
                    outside = LocalGlassHaze.current
                    GlassBackdrop {
                        inside = LocalGlassHaze.current
                    }
                    beside = LocalGlassHaze.current
                }
            }
        }.use {
            assertNotNull("a scene provides the blur", outside)
            assertNull("the backdrop is what is blurred, so it has none of its own", inside)
            assertSame("a sibling of the backdrop frosts the same blur", outside, beside)
        }
    }

    @Test
    fun `should have no blur outside any scene, and a backdrop there is a plain box`() {
        var bare: GlassHaze? = null
        var backdrop: GlassHaze? = null
        ComposeSemanticsHost {
            MyApplicationTheme {
                bare = LocalGlassHaze.current
                GlassBackdrop { backdrop = LocalGlassHaze.current }
            }
        }.use {
            assertNull(bare)
            assertNull(backdrop)
        }
    }

    @Test
    fun `should hold the blur back while a still is active and give it again after`() {
        var still by mutableStateOf(true)
        var seen: GlassHaze? = null
        ComposeSemanticsHost {
            MyApplicationTheme {
                GlassScene {
                    GlassStill(active = still) {
                        seen = LocalGlassHaze.current
                        Box {}
                    }
                }
            }
        }.use { host ->
            assertNull(seen)

            still = false
            host.settle()

            assertNotNull(seen)
        }
    }
}
