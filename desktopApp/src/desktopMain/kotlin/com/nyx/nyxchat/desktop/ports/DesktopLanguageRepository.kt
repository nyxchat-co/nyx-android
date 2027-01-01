package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.desktop.storage.DesktopSettings
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.model.SupportedLanguages
import com.nyx.nyxchat.domain.repository.LanguageRepository
import com.nyx.nyxchat.resources.ResourceLocaleSource
import com.nyx.nyxchat.ui.platform.ProcessLocale
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The app's language on this computer, which is also the process's default locale while the app runs. */
@Singleton
class DesktopLanguageRepository @Inject constructor(
    private val settings: DesktopSettings,
) : LanguageRepository,
    ResourceLocaleSource {
    private val _locale = MutableStateFlow(supported(settings.languageCode) ?: supported(ProcessLocale.computer.language) ?: Locale.ENGLISH)
    val locale: StateFlow<Locale> = _locale.asStateFlow()

    init {
        ProcessLocale.follow(_locale.value)
    }

    override val current: Locale get() = _locale.value

    override suspend fun getAvailableLanguages(): List<Language> = SupportedLanguages.ALL

    override suspend fun getCurrentLanguage(): Language = SupportedLanguages.ALL.first { it.code == _locale.value.language }

    override suspend fun setCurrentLanguage(languageCode: String) {
        val chosen = requireNotNull(supported(languageCode)) { "Unsupported language code: $languageCode" }
        settings.languageCode = languageCode
        // Before the value, so what the new one draws again reads it
        ProcessLocale.follow(chosen)
        _locale.value = chosen
    }

    private fun supported(code: String?): Locale? = code?.takeIf { wanted -> SupportedLanguages.ALL.any { it.code == wanted } }?.let { ProcessLocale.of(it) }
}
