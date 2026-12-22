package com.nyx.nyxchat.ui.common

import com.nyx.nyxchat.domain.model.AppError

/**
 * Represents the state of a UI component
 */
data class UiState<T>(
    val data: T? = null,
    val isLoading: Boolean = false,
    val error: AppError? = null,
) {
    val isSuccess: Boolean
        get() = data != null && !isLoading && error == null
}

/**
 * Extension functions for UiState
 */
fun <T> UiState<T>.toLoading(): UiState<T> = copy(isLoading = true, error = null)

fun <T> UiState<T>.toSuccess(data: T): UiState<T> = copy(data = data, isLoading = false, error = null)

fun <T> UiState<T>.toError(error: AppError): UiState<T> = copy(isLoading = false, error = error)
