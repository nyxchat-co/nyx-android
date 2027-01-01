package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationCall
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.ui.platform.ProcessLocale
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.After
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalTestApi::class)
class ChatItemLanguageTest {
    private val computer = ProcessLocale.computer
    private val computerFormats = ProcessLocale.computerFormats

    @After
    fun tearDown() {
        Locale.setDefault(computer)
        Locale.setDefault(Locale.Category.FORMAT, computerFormats)
    }

    @Test
    fun `a row already on the screen takes the digits of a language picked while it stands`() = runComposeUiTest {
        var language by mutableStateOf(Locale.ENGLISH)
        ProcessLocale.follow(language)
        val at = 1_800_000_000_000
        val row = Conversation.noteToSelf("n").copy(lastCall = ConversationCall(CallDirection.OUTGOING, CallMedia.AUDIO, CallOutcome.ANSWERED, at))
        setContent {
            CompositionLocalProvider(LocalResourceLocale provides language) {
                MyApplicationTheme { ChatItem(conversation = row, onClick = {}) }
            }
        }
        fun time(locale: Locale) = SimpleDateFormat("HH:mm", locale).format(Date(at))
        onNodeWithText(time(Locale.ENGLISH), useUnmergedTree = true).assertExists()

        val arabic = Locale.forLanguageTag("ar")
        ProcessLocale.follow(arabic)
        language = arabic

        onNodeWithText(time(arabic), useUnmergedTree = true).assertExists()
    }
}
