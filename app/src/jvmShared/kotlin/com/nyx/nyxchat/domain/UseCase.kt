package com.nyx.nyxchat.domain

/**
 * Base interface for use cases that return a result
 */
interface UseCase<in P, out R> {
    suspend operator fun invoke(params: P): R
}

/**
 * Base interface for use cases that don't require parameters
 */
interface NoParamsUseCase<out R> {
    suspend operator fun invoke(): R
}

/**
 * Base interface for synchronous use cases
 */
interface SyncUseCase<in P, out R> {
    operator fun invoke(params: P): R
}

/**
 * Base interface for synchronous use cases without parameters
 */
interface NoParamsSyncUseCase<out R> {
    operator fun invoke(): R
}
