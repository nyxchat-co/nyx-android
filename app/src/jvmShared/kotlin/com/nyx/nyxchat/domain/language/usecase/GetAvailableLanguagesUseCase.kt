package com.nyx.nyxchat.domain.language.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.repository.LanguageRepository
import javax.inject.Inject

/**
 * Use case for getting all available languages with current selection state
 */
class GetAvailableLanguagesUseCase @Inject constructor(
    private val languageRepository: LanguageRepository,
) : NoParamsUseCase<GetAvailableLanguagesUseCase.Result> {

    sealed class Result {
        data class Success(val languages: List<Language>) : Result()
        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(): Result = try {
        val availableLanguages = languageRepository.getAvailableLanguages()
        val currentLanguage = languageRepository.getCurrentLanguage()

        // Mark current language as selected
        val languagesWithSelection = availableLanguages.map { language ->
            language.copy(isSelected = language.code == currentLanguage.code)
        }

        Result.Success(languagesWithSelection)
    } catch (e: Exception) {
        Result.Error(e.message ?: "Failed to get available languages")
    }
}
