package com.nyx.nyxchat.utils.logging

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a kept warning or error says in a release build: no feature name, only the type of a platform exception. */
class LoggerNeutralTextTest {
    private class WhistleCloseFailure : Exception()

    @Test
    fun `should name only a platform exception type and nothing of the feature`() {
        assertEquals("warning", Logger.neutralText(null))
        assertEquals("IllegalStateException", Logger.neutralText(IllegalStateException("whistle thread closed")))
        assertEquals("failure", Logger.neutralText(WhistleCloseFailure()))
    }
}
