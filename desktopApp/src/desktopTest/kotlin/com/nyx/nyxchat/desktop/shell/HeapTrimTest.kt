package com.nyx.nyxchat.desktop.shell

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class HeapTrimTest {
    private val focused = MutableStateFlow(true)
    private var busy = false
    private var collections = 0
    private val trim = HeapTrim(focused, { busy }, { collections++ })

    @Test
    fun `a window left alone is collected once`() = runTest {
        backgroundScope.launch { trim.run() }
        advanceTimeBy(HeapTrim.AFTER_MS * 3)
        assertEquals(0, collections)
        focused.value = false
        advanceTimeBy(HeapTrim.AFTER_MS * 10)
        assertEquals(1, collections)
    }

    @Test
    fun `a window that gets the focus back in time is not collected`() = runTest {
        focused.value = false
        backgroundScope.launch { trim.run() }
        advanceTimeBy(HeapTrim.AFTER_MS - 1)
        focused.value = true
        advanceTimeBy(HeapTrim.AFTER_MS * 2)
        assertEquals(0, collections)
    }

    @Test
    fun `a call puts it off until it has ended`() = runTest {
        focused.value = false
        busy = true
        backgroundScope.launch { trim.run() }
        advanceTimeBy(HeapTrim.AFTER_MS * 5)
        assertEquals(0, collections)
        busy = false
        advanceTimeBy(HeapTrim.AFTER_MS + 1)
        assertEquals(1, collections)
    }
}
