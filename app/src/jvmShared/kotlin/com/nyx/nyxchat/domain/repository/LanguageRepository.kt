package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.Language

/**
 * Repository interface for language management
 */
interface LanguageRepository {
    /**
     * Gets all available languages
     */
    suspend fun getAvailableLanguages(): List<Language>

    /**
     * Gets the currently selected language
     */
    suspend fun getCurrentLanguage(): Language

    /**
     * Sets the current language
     */
    suspend fun setCurrentLanguage(languageCode: String)
}
