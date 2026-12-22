package com.nyx.nyxchat.domain.model

/**
 * A sealed class that encapsulates the result of an operation.
 *
 * This class represents one of three possible states:
 * - Success: The operation completed successfully with a result
 * - Error: The operation failed with an error
 * - Loading: The operation is in progress
 *
 * Use this class to handle async operations in a type-safe way,
 * ensuring all possible states are handled.
 *
 * @param T The type of data in case of success
 */
sealed class Result<out T> {
    /**
     * Represents a successful operation with the resulting data.
     *
     * @property data The successful result data
     */
    data class Success<out T>(val data: T) : Result<T>()

    /**
     * Represents a failed operation with error details.
     *
     * @property exception The [AppError] that caused the failure
     */
    data class Error(val exception: AppError) : Result<Nothing>()

    /**
     * Represents an ongoing operation.
     */
    object Loading : Result<Nothing>()
}

/**
 * Performs the given action on the encapsulated value if this instance represents success.
 *
 * @param action The action to perform on the success value
 * @return The original Result for chaining
 */
inline fun <T> Result<T>.onSuccess(action: (value: T) -> Unit): Result<T> {
    if (this is Result.Success) {
        action(data)
    }
    return this
}

/**
 * Performs the given action on the encapsulated error if this instance represents failure.
 *
 * @param action The action to perform on the error
 * @return The original Result for chaining
 */
inline fun <T> Result<T>.onError(action: (error: AppError) -> Unit): Result<T> {
    if (this is Result.Error) {
        action(exception)
    }
    return this
}

/**
 * Maps a [Result] of type [T] to a [Result] of type [R].
 *
 * The transform function is only applied if the Result is Success.
 * Error and Loading states are propagated as-is.
 *
 * @param transform Function to transform the success value
 * @return A new Result with the transformed value or the original error/loading state
 */
inline fun <T, R> Result<T>.map(transform: (T) -> R): Result<R> = when (this) {
    is Result.Success -> Result.Success(transform(data))
    is Result.Error -> this
    is Result.Loading -> this
}

/**
 * Returns the encapsulated value if this instance represents success, or null otherwise.
 *
 * Useful for cases where you want to ignore errors and loading states.
 *
 * @return The success value or null
 */
fun <T> Result<T>.getOrNull(): T? = when (this) {
    is Result.Success -> data
    else -> null
}

/**
 * Returns the encapsulated value if this instance represents success, or the default value otherwise.
 *
 * @param defaultValue The value to return if not successful
 * @return The success value or the provided default
 */
fun <T> Result<T>.getOrDefault(defaultValue: T): T = when (this) {
    is Result.Success -> data
    else -> defaultValue
}
