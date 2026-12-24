package com.nyx.nyxchat.di

import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The scopes that run the background work (the application scope and the WebSocket scope) end a
 * job that met the locked database quietly, and report anything else.
 *
 * A one-shot read after the lock fails with [KeyGateClosedException]; a scope with no last-resort
 * handler turns that into an uncaught exception on a worker thread, which kills the process.
 */
class BackgroundScopeHandlerTest {

    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun recordUncaught() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, failure -> uncaught += failure }
    }

    @After
    fun restoreUncaught() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
    }

    private fun lockRefusal() = KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)

    private fun failIn(scope: CoroutineScope, failure: Throwable) = runBlocking { scope.launch { throw failure }.join() }

    @Test
    fun `the WebSocket scope drops a job that met the lock`() {
        failIn(WebSocketModule.provideWebSocketCoroutineScope(), lockRefusal())

        assertTrue("A lock refusal went uncaught: $uncaught", uncaught.isEmpty())
    }

    @Test
    fun `the WebSocket scope drops a job whose lock refusal is the cause of another failure`() {
        failIn(WebSocketModule.provideWebSocketCoroutineScope(), IllegalStateException("read failed", lockRefusal()))

        assertTrue("A wrapped lock refusal went uncaught: $uncaught", uncaught.isEmpty())
    }

    @Test
    fun `the WebSocket scope drops a job that met a database it cannot read`() {
        failIn(WebSocketModule.provideWebSocketCoroutineScope(), IllegalStateException("read failed", ChatsDamagedException(IllegalStateException())))

        assertTrue("A refused database went uncaught: $uncaught", uncaught.isEmpty())
    }

    @Test
    fun `the WebSocket scope still reports any other failure`() {
        val failure = IllegalStateException("a real bug")

        failIn(WebSocketModule.provideWebSocketCoroutineScope(), failure)

        assertEquals(listOf<Throwable>(failure), uncaught.toList())
    }

    @Test
    fun `the application scope behaves the same way`() {
        val scope = ApplicationScopeModule.provideApplicationScope(kotlinx.coroutines.Dispatchers.IO)

        failIn(scope, lockRefusal())

        assertTrue("A lock refusal went uncaught: $uncaught", uncaught.isEmpty())
    }
}
