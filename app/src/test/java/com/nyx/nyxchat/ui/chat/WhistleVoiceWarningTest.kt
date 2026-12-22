package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.attachment.WhistleVoiceWarningRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class WhistleVoiceWarningTest {
    private class FakeRepository(var seen: Boolean = false) : WhistleVoiceWarningRepository {
        override fun isSeen() = seen
        override fun markSeen() {
            seen = true
        }
    }

    @Test
    fun `the warning shows on the first whistle press only, and a press outside a whistle never shows it`() {
        data class Case(val name: String, val presses: List<Boolean>, val mayRecord: List<Boolean>, val shownAtEnd: Boolean)
        listOf(
            Case("whistle twice", listOf(true, true), listOf(false, true), true),
            Case("not a whistle", listOf(false, false), listOf(true, true), false),
            Case("direct chat then whistle", listOf(false, true), listOf(true, false), true),
        ).forEach { case ->
            val viewModel = WhistleVoiceWarningViewModel(FakeRepository())
            val answers = case.presses.map { viewModel.onMicPressed(isWhistle = it) }
            assertEquals(case.name, case.mayRecord, answers)
            assertEquals(case.name, case.shownAtEnd, viewModel.visible.value)
        }
    }

    @Test
    fun `dismissing the warning hides it and it does not return`() {
        val viewModel = WhistleVoiceWarningViewModel(FakeRepository())
        viewModel.onMicPressed(isWhistle = true)
        viewModel.onDismissed()
        assertEquals(false, viewModel.visible.value)
        assertEquals(true, viewModel.onMicPressed(isWhistle = true))
        assertEquals(false, viewModel.visible.value)
    }
}
