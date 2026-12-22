package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.model.SupportedLanguages
import com.nyx.nyxchat.domain.repository.LanguageRepository
import com.nyx.nyxchat.resources.ResourceLocaleSource
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class DesktopLanguageRepository @Inject constructor() : LanguageRepository, ResourceLocaleSource {
    private val _locale = MutableStateFlow(initialLocale())
    val locale: StateFlow<Locale> = _locale.asStateFlow()

    override val current: Locale get() = _locale.value

    override suspend fun getAvailableLanguages(): List<Language> = SupportedLanguages.ALL

    override suspend fun getCurrentLanguage(): Language = SupportedLanguages.ALL.first { it.code == _locale.value.language }

    override suspend fun setCurrentLanguage(languageCode: String) {
        require(SupportedLanguages.ALL.any { it.code == languageCode }) { "Unsupported language code: $languageCode" }
        _locale.value = Locale.forLanguageTag(languageCode)
    }

    private fun initialLocale(): Locale {
        val system = Locale.getDefault()
        return if (SupportedLanguages.ALL.any { it.code == system.language }) Locale.forLanguageTag(system.language) else Locale.ENGLISH
    }
}
