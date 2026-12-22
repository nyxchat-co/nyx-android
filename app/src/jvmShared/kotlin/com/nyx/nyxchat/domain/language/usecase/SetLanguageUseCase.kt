package com.nyx.nyxchat.domain.language.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.LanguageRepository
import javax.inject.Inject

/**
 * Use case for setting the current language
 */
class SetLanguageUseCase @Inject constructor(
    private val languageRepository: LanguageRepository,
) : UseCase<SetLanguageUseCase.Params, SetLanguageUseCase.Result> {

    data class Params(val languageCode: String)

    sealed class Result {
        object Success : Result()
        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result {
        return try {
            if (params.languageCode.isBlank()) {
                return Result.Error("Language code cannot be empty")
            }

            languageRepository.setCurrentLanguage(params.languageCode)
            Result.Success
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to set language")
        }
    }
}
