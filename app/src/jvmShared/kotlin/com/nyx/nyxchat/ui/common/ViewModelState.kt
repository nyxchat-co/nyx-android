package com.nyx.nyxchat.ui.common

/**
 * Base interface for all UI states in ViewModels
 */
interface ViewModelState {
    val isLoading: Boolean
    val error: String?
}

/**
 * Common UI state pattern with loading and error handling
 */
data class CommonUiState<T>(
    override val isLoading: Boolean = false,
    override val error: String? = null,
    val data: T? = null,
) : ViewModelState

/**
 * Extension functions for state updates
 */
fun <T> CommonUiState<T>.toLoading(): CommonUiState<T> = copy(isLoading = true, error = null)

fun <T> CommonUiState<T>.toError(error: String): CommonUiState<T> = copy(isLoading = false, error = error, data = null)

fun <T> CommonUiState<T>.toSuccess(data: T): CommonUiState<T> = copy(isLoading = false, error = null, data = data)

/**
 * Sealed class for representing different states of an operation
 */
sealed class OperationState<out T> {
    object Idle : OperationState<Nothing>()

    object Loading : OperationState<Nothing>()

    data class Success<T>(val data: T) : OperationState<T>()

    data class Error(val message: String) : OperationState<Nothing>()
}
