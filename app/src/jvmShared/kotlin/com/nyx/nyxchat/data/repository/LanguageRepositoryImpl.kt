package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferencesInterface
import com.nyx.nyxchat.data.localization.LocaleManagerInterface
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.model.SupportedLanguages
import com.nyx.nyxchat.domain.repository.LanguageRepository
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of LanguageRepository
 */
@Singleton
class LanguageRepositoryImpl @Inject constructor(
    private val userPreferences: UserPreferencesInterface,
    private val localeManager: LocaleManagerInterface,
) : LanguageRepository {

    companion object {
        private const val TAG = "LanguageRepository"
        private const val DEFAULT_LANGUAGE_CODE = "en"
    }

    override suspend fun getAvailableLanguages(): List<Language> = SupportedLanguages.ALL

    override suspend fun getCurrentLanguage(): Language {
        // Always trust the saved preference as the source of truth
        val currentCode = userPreferences.getLanguageCode() ?: DEFAULT_LANGUAGE_CODE
        Logger.d(TAG, "getCurrentLanguage: savedCode=$currentCode")

        return SupportedLanguages.ALL.find { it.code == currentCode }
            ?: SupportedLanguages.ALL.first { it.code == DEFAULT_LANGUAGE_CODE }
    }

    override suspend fun setCurrentLanguage(languageCode: String) {
        try {
            // Validate that the language code is supported
            val isValidLanguage = SupportedLanguages.ALL.any { it.code == languageCode }
            if (!isValidLanguage) {
                val supportedCodes = SupportedLanguages.ALL.map { it.code }
                Logger.e(TAG, "Unsupported language code: $languageCode. Supported: $supportedCodes")
                throw IllegalArgumentException("Unsupported language code: $languageCode")
            }

            Logger.d(TAG, "setCurrentLanguage: saving $languageCode")
            userPreferences.saveLanguageCode(languageCode)
            localeManager.setAppLocale(languageCode)
            Logger.d(TAG, "setCurrentLanguage: completed for $languageCode")
        } catch (e: Exception) {
            // Log error and re-throw to let the UI handle it appropriately
            Logger.e(TAG, "Failed to set language: $languageCode", e)

            // If it's not a validation error, try to recover by falling back to default
            if (e !is IllegalArgumentException && languageCode != DEFAULT_LANGUAGE_CODE) {
                Logger.w(TAG, "Attempting fallback to default language: $DEFAULT_LANGUAGE_CODE")
                try {
                    userPreferences.saveLanguageCode(DEFAULT_LANGUAGE_CODE)
                    localeManager.setAppLocale(DEFAULT_LANGUAGE_CODE)
                } catch (fallbackError: Exception) {
                    Logger.e(TAG, "Fallback to default language also failed", fallbackError)
                }
            }
            throw e
        }
    }
}
