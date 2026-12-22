package com.nyx.nyxchat.utils.logging

import kotlin.system.measureTimeMillis

/**
 * Utility object for tracking performance metrics of operations.
 *
 * Provides methods to measure execution time, track custom metrics,
 * and monitor memory usage. All measurements are automatically logged
 * using the [Logger] with appropriate tags for easy filtering.
 *
 * Performance logs are recorded in debug builds and for operations
 * exceeding the performance threshold in release builds.
 */
object PerformanceTracker {
    /**
     * Measures and logs the execution time of a suspend function.
     *
     * The duration is automatically logged with the "PERF_" prefix
     * for easy filtering in logs.
     *
     * @param T The return type of the operation
     * @param tag Log tag for categorizing the measurement
     * @param operation Description of the operation being measured
     * @param block The suspend function to measure
     * @return The result of the executed block
     */
    suspend inline fun <T> measureSuspend(
        tag: String,
        operation: String,
        crossinline block: suspend () -> T,
    ): T {
        val result: T
        val duration =
            measureTimeMillis {
                result = block()
            }
        Logger.performance(tag, operation, duration)
        return result
    }

    /**
     * Measures and logs the execution time of a regular (non-suspend) function.
     *
     * The duration is automatically logged with the "PERF_" prefix
     * for easy filtering in logs.
     *
     * @param T The return type of the operation
     * @param tag Log tag for categorizing the measurement
     * @param operation Description of the operation being measured
     * @param block The function to measure
     * @return The result of the executed block
     */
    inline fun <T> measure(
        tag: String,
        operation: String,
        crossinline block: () -> T,
    ): T {
        val result: T
        val duration =
            measureTimeMillis {
                result = block()
            }
        Logger.performance(tag, operation, duration)
        return result
    }
}
