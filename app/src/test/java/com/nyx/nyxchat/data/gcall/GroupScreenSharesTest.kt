package com.nyx.nyxchat.data.gcall

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupScreenSharesTest {
    private val calls = mutableListOf<String?>()
    private var wanted = false
    private var failures = 0
    private var startAnswer = CompletableDeferred<Boolean>()

    private fun TestScope.shares() = GroupScreenShares(
        scope = backgroundScope,
        publish = { source ->
            calls += source
            if (source != null) startAnswer.await() else true
        },
        wanted = { wanted },
        failed = { failures++ },
    )

    @Test
    fun `should take a late start down when the person stopped while it waited`() = runTest(StandardTestDispatcher()) {
        // Given
        val shares = shares()
        wanted = true
        shares.request("screen-1")
        runCurrent()

        // When
        wanted = false
        shares.request(null)
        startAnswer.complete(true)
        runCurrent()

        // Then
        assertEquals(listOf("screen-1", null), calls)
    }

    @Test
    fun `should keep a start that is still wanted when it returns`() = runTest(StandardTestDispatcher()) {
        // Given
        val shares = shares()
        wanted = true

        // When
        shares.request("screen-1")
        startAnswer.complete(true)
        runCurrent()

        // Then
        assertEquals(listOf<String?>("screen-1"), calls)
    }

    @Test
    fun `should tell that a start failed and send no stop for it`() = runTest(StandardTestDispatcher()) {
        // Given
        val shares = shares()
        wanted = true

        // When
        shares.request("screen-1")
        startAnswer.complete(false)
        shares.request(null)
        runCurrent()

        // Then
        assertEquals(listOf<String?>("screen-1"), calls)
        assertEquals(1, failures)
    }

    @Test
    fun `should stop a share that ended by itself`() = runTest(StandardTestDispatcher()) {
        // Given
        val shares = shares()
        wanted = true
        shares.request("screen-1")
        startAnswer.complete(true)
        runCurrent()

        // When
        wanted = false
        shares.request(null)
        runCurrent()

        // Then
        assertEquals(listOf("screen-1", null), calls)
    }
}
