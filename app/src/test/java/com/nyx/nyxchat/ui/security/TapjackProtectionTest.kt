package com.nyx.nyxchat.ui.security

import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.Window
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tapjacking protection: touches the decor view gets while another window covers it are dropped on
 * every API level, and from API 31 the system hides other apps' overlays while the window shows.
 * When such a touch arrives, the user is told once in a while why taps stop.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class TapjackProtectionTest {

    private fun windowOver(decor: View): Window = mock<Window>().also { whenever(it.decorView).thenReturn(decor) }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should drop obscured touches and ask for no overlay hiding below API 31`() {
        val decor = mock<View>()
        val window = windowOver(decor)

        TapjackProtection.apply(window) {}

        verify(decor).filterTouchesWhenObscured = true
        verify(window).decorView
        verify(window).callback
        verifyNoMoreInteractions(window)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun `should also hide other apps' overlays from API 31`() {
        val decor = mock<View>()
        val window = windowOver(decor)

        TapjackProtection.apply(window) {}

        verify(decor).filterTouchesWhenObscured = true
        verify(window).setHideOverlayWindows(true)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `should protect the window of a real view on the newest API`() {
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()

        TapjackProtection.apply(activity.window) {}

        assertTrue(activity.window.decorView.filterTouchesWhenObscured)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should tell the user why taps stop when a touch starts flagged as obscured`() {
        val activity = activity()
        var notices = 0
        TapjackProtection.apply(activity.window) { notices++ }

        activity.window.callback.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED))

        assertEquals(1, notices)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should stay quiet for a touch that is not obscured and for one that is not a down`() {
        val activity = activity()
        var notices = 0
        TapjackProtection.apply(activity.window) { notices++ }

        activity.window.callback.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 0))
        activity.window.callback.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        activity.window.callback.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, MotionEvent.FLAG_WINDOW_IS_OBSCURED))

        assertEquals(0, notices)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should show the notice at most once in the interval`() {
        val activity = activity()
        var now = 1_000_000L
        var notices = 0
        TapjackProtection.apply(activity.window, { notices++ }) { now }
        val obscured = { activity.window.callback.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, MotionEvent.FLAG_WINDOW_IS_OBSCURED)) }

        obscured()
        now += TapjackProtection.NOTICE_INTERVAL_MS - 1
        obscured()
        assertEquals(1, notices)

        now += 1
        obscured()
        assertEquals(2, notices)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should wrap the callback once however often it is applied`() {
        val activity = activity()
        TapjackProtection.apply(activity.window) {}
        val wrapped = activity.window.callback

        TapjackProtection.apply(activity.window) {}

        assertSame(wrapped, activity.window.callback)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should hand every touch on to the callback it wraps`() {
        val inner = mock<Window.Callback>()
        val window = mock<Window>()
        val decor = mock<View>()
        whenever(window.decorView).thenReturn(decor)
        whenever(window.callback).thenReturn(inner)
        TapjackProtection.apply(window) {}
        val captor = argumentCaptor<Window.Callback>()
        verify(window).callback = captor.capture()
        val event = touch(MotionEvent.ACTION_DOWN, 0)
        whenever(inner.dispatchTouchEvent(event)).thenReturn(true)

        assertTrue(captor.firstValue.dispatchTouchEvent(event))
        captor.firstValue.onPointerCaptureChanged(true)
        captor.firstValue.onProvideKeyboardShortcuts(null, null, 3)

        verify(inner).dispatchTouchEvent(event)
        verify(inner).onPointerCaptureChanged(true)
        verify(inner).onProvideKeyboardShortcuts(null, null, 3)
    }

    private fun activity() = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()

    private fun touch(action: Int, flags: Int): MotionEvent = MotionEvent.obtain(
        0L,
        0L,
        action,
        1,
        arrayOf(MotionEvent.PointerProperties().apply { id = 0 }),
        arrayOf(
            MotionEvent.PointerCoords().apply {
                x = 1f
                y = 1f
            },
        ),
        0,
        0,
        1f,
        1f,
        0,
        0,
        0,
        flags,
    )

    @Test
    fun `should be applied by the activity and by every secure dialog window`() {
        val activity = LayerSources.blankComments(LayerSources.file("ui/MainActivity.kt").readText())
        val dialog = LayerSources.blankComments(LayerSources.file("ui/security/SecureDialogWindow.kt").readText())

        assertTrue("MainActivity applies it", activity.contains("TapjackProtection.apply(window)"))
        assertTrue("a dialog window applies it", dialog.contains("TapjackProtection.apply(window)"))
    }

    @Test
    fun `should hold the permission the overlay hiding needs`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()

        assertTrue(manifest.contains("""<uses-permission android:name="android.permission.HIDE_OVERLAY_WINDOWS" />"""))
    }
}
