package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.domain.sync.SyncRules
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncRulesTest {

    private data class Case(val t: String, val fromMain: Boolean, val toMain: Boolean, val allowed: Boolean)

    @Test
    fun `an item travels only when its sender and receiver may send and take it`() {
        val mainOnly = listOf("lists", "snapshot", "tokens", "ring", "answer", "recv", "unlink", "account-delete")
        val linkedOnly = listOf("device-keys", "ask")
        val either = listOf("sent", "read", "conv", "local-delete", "settings", "contact")
        val cases = mainOnly.flatMap { listOf(Case(it, fromMain = true, toMain = false, allowed = true), Case(it, fromMain = false, toMain = true, allowed = false), Case(it, fromMain = false, toMain = false, allowed = false)) } +
            linkedOnly.flatMap { listOf(Case(it, fromMain = false, toMain = true, allowed = true), Case(it, fromMain = true, toMain = false, allowed = false), Case(it, fromMain = false, toMain = false, allowed = false)) } +
            either.flatMap { listOf(Case(it, fromMain = true, toMain = false, allowed = true), Case(it, fromMain = false, toMain = true, allowed = true)) } +
            Case("teleport", fromMain = true, toMain = false, allowed = false)

        for (case in cases) {
            assertEquals(case.toString(), case.allowed, SyncRules.mayTravel(case.t, case.fromMain, case.toMain))
        }
    }

    @Test
    fun `the three sender classes cover every kind of item once`() {
        assertEquals(SyncRules.KINDS.size, SyncRules.MAIN_ONLY.size + SyncRules.LINKED_ONLY.size + SyncRules.EITHER.size)
    }
}
