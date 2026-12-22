package com.nyx.nyxchat.ui.security

import android.os.Bundle
import android.os.Parcel
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The rule behind `MainActivity`'s restore: instance state reaches `super.onCreate` only when this
 * process saved it. State from an earlier process, or with no token at all, is dropped, so the app
 * opens on the PIN. A recreation inside the process keeps its state. The whole path, back stack
 * and ViewModels included, is pinned by [ProcessDeathRestoreTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ProcessInstanceStateTest {

    private val thisProcess = ProcessInstanceState("this process")
    private val earlierProcess = ProcessInstanceState("an earlier process")

    @Test
    fun `should restore the state this process saved`() {
        // Given - a rotation: the state was saved and comes back in the same process
        val saved = savedBy(thisProcess)

        // When
        val restorable = thisProcess.restorable(saved)

        // Then - handed back whole
        assertSame(saved, restorable)
        assertEquals(SCREEN, restorable?.getString(KEY_SCREEN))
    }

    @Test
    fun `should drop the state an earlier process saved`() {
        // Given - the system killed the backgrounded app and recreates it from the recents screen
        val saved = savedBy(earlierProcess).parceled()

        // When / Then
        assertNull(thisProcess.restorable(saved))
    }

    @Test
    fun `should drop saved state that carries no process token`() {
        // Given - state that no stamp marked, whoever saved it
        val saved = Bundle().apply { putString(KEY_SCREEN, SCREEN) }

        // When / Then
        assertNull(thisProcess.restorable(saved))
    }

    @Test
    fun `should leave a launch without saved state without saved state`() {
        assertNull(thisProcess.restorable(null))
    }

    @Test
    fun `should restore what this process saved after the state went through a parcel`() {
        // Given - the system keeps saved state as a parcel even while the process lives
        val saved = savedBy(ProcessInstanceState.current).parceled()

        // When
        val restorable = ProcessInstanceState.current.restorable(saved)

        // Then
        assertEquals(SCREEN, restorable?.getString(KEY_SCREEN))
    }

    private fun savedBy(process: ProcessInstanceState): Bundle = Bundle().apply {
        putString(KEY_SCREEN, SCREEN)
        process.stamp(this)
    }

    private fun Bundle.parceled(): Bundle {
        val parcel = Parcel.obtain()
        return try {
            writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            Bundle.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    private companion object {
        const val KEY_SCREEN = "screen"
        const val SCREEN = "chat/conversation-1"
    }
}
