package com.nyx.nyxchat.ui.error

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.navia_core.InternalException

/** [toAppError]: what an error becomes before a banner, a state or a log line can carry it. */
class ErrorHandlerTest {

    private val panic = "panicked at did:peer:2.EzSecretDid, /data/user/0/com.nyx.nyxchat/files/navia.db"

    @Test
    fun `should name a Rust panic by its type and carry none of its text`() {
        val error = InternalException(panic).toAppError()

        assertTrue(error is AppError.UnknownError)
        assertEquals("InternalException", error.message)
        assertNull("the panic is not kept as the cause either", error.cause)
    }

    @Test
    fun `should print no text of a Rust panic`() {
        val error = InternalException(panic).toAppError()

        assertFalse(error.toString().contains("did:peer"))
        assertFalse(error.toString().contains("navia.db"))
    }

    @Test
    fun `should keep the message of an ordinary unexpected error`() {
        val error = IllegalStateException("a state").toAppError()

        assertEquals(AppError.UnknownError("a state", error.cause), error)
    }

    @Test
    fun `should show an error as an error notice, with a retry when it has an action`() {
        val notifier = InAppNotifier()
        var retried = false

        ErrorHandlerImpl(notifier).handleError(IllegalStateException("a state")) { retried = true }

        val shown = notifier.takeEarly()!!
        assertEquals(NoticeTone.Error, shown.tone)
        assertEquals(R.string.error_general_something_wrong, shown.title.res)
        assertEquals(R.string.error_action_retry, shown.action?.labelRes)
        shown.action?.onClick?.invoke()
        assertTrue(retried)
    }
}
