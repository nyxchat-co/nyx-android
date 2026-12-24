package com.nyx.nyxchat.data.diag

import androidx.compose.runtime.MonotonicFrameClock
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

class QuietRefusalsTest {
    private val original = Thread.getDefaultUncaughtExceptionHandler()
    private val reached = java.util.concurrent.CopyOnWriteArrayList<Throwable>()

    @Before
    fun setUp() {
        Thread.setDefaultUncaughtExceptionHandler { _, failure -> reached += failure }
        QuietRefusals.install()
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original)
        // kotlinx-coroutines-test keeps what no coroutine caught, and would fail the next test of the process with it
        runCatching { runTest { } }
    }

    @Test
    fun `a refusal no coroutine caught ends nothing, and a composition's or any other failure still reaches the crash handler`() = runBlocking {
        val frames = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R = onFrame(0)
        }
        val closed = KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
        val inAComposition = ChatsDamagedException(IllegalStateException())
        val other = IllegalStateException()
        val cases = listOf<Pair<Throwable, CoroutineContext>>(
            RuntimeException(ChatsDamagedException(IllegalStateException())) to EmptyCoroutineContext,
            closed to EmptyCoroutineContext,
            inAComposition to frames,
            other to EmptyCoroutineContext,
        )

        for ((failure, context) in cases) CoroutineScope(SupervisorJob() + Dispatchers.Default + context).launch { throw failure }.join()

        assertEquals(listOf(inAComposition, other), reached.toList())
    }
}
