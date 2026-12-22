package com.nyx.nyxchat.ui.welcome.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.search.SearchText
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import dev.chrisbanes.haze.HazeState

/**
 * Language selection modal
 * Transparent backdrop with blur effect and bottom sheet design.
 *
 * [hazeState] is the host screen's blur source (the screen applies `Modifier.hazeSource` to the content
 * under this modal while it shows). A screen that blurs its own content instead, as the welcome
 * screen does, leaves it null.
 */
@Composable
fun LanguageSelectionModal(
    languages: List<Language>,
    onLanguageSelected: (String) -> Unit,
    onDismiss: () -> Unit,
    hazeState: HazeState? = null,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val filteredLanguages = remember(languages, searchQuery) {
        if (searchQuery.isBlank()) {
            languages
        } else {
            val matches = SearchText.matcherFor(searchQuery)
            languages.filter { matches(it.displayName) }
        }
    }

    BottomSheetModal(
        title = stringResource(R.string.settings_language_label),
        onDismiss = onDismiss,
        hazeState = hazeState,
        scrollable = false,
    ) {
        GlassTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = stringResource(R.string.search_languages),
            leadingIcon = NyxIcons.Search,
            singleLine = true,
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Language list
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(4.dp), // Added spacing between languages
        ) {
            items(filteredLanguages) { language ->
                LanguageItem(
                    language = language,
                    onClick = { onLanguageSelected(language.code) },
                )
            }
        }
    }
}

@Composable
private fun LanguageItem(
    language: Language,
    onClick: () -> Unit,
) {
    // The mark is the only selection cue, and it is a sibling glyph rather than a state, so a
    // plain `clickable` row announced nothing about which language is active. `selectable`
    // carries the state; `stateDescription` names it in words.
    val stateLabel = if (language.isSelected) {
        stringResource(R.string.content_desc_member_selected)
    } else {
        stringResource(R.string.content_desc_member_not_selected)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = language.isSelected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { stateDescription = stateLabel }
            .background(
                if (language.isSelected) {
                    NyxTheme.colors.content.copy(alpha = 0.05f)
                } else {
                    Color.Transparent
                },
                RoundedCornerShape(11.dp),
            )
            .padding(horizontal = 12.dp, vertical = if (language.isSelected) 4.dp else 0.dp)
            .height(40.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = language.displayName,
            fontFamily = BricolageGrotesque,
            fontSize = 16.sp,
            color = if (language.isSelected) NyxTheme.colors.content else NyxTheme.colors.contentSecondary,
            letterSpacing = tracked((-0.8).sp), // tracking-[-0.8px]
            fontWeight = FontWeight.Normal,
        )

        SelectionMark(selected = language.isSelected)
    }
}

// Multi-locale preview annotations for language selection modal
@Preview(locale = "en", name = "English")
@Preview(locale = "es", name = "Spanish")
@Preview(locale = "ar", name = "Arabic RTL")
@Preview(locale = "de", name = "German")
@Composable
fun LanguageSelectionModalPreview() {
    val sampleLanguages = listOf(
        Language(code = "sr", displayName = "Srpski"),
        Language(code = "ru", displayName = "Русский"),
        Language(code = "en", displayName = "English", isSelected = true),
        Language(code = "es", displayName = "Español"),
        Language(code = "fr", displayName = "Français"),
        Language(code = "de", displayName = "Deutsch"),
        Language(code = "it", displayName = "Italiano"),
        Language(code = "pt", displayName = "Português"),
        Language(code = "zh", displayName = "中文"),
        Language(code = "ja", displayName = "日本語"),
        Language(code = "ko", displayName = "한국어"),
        Language(code = "ar", displayName = "العربية"),
        Language(code = "fa", displayName = "فارسی"),
    )

    LanguageSelectionModal(
        languages = sampleLanguages,
        onLanguageSelected = { },
        onDismiss = { },
    )
}
