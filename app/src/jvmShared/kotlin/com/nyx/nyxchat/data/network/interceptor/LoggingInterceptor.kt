package com.nyx.nyxchat.data.network.interceptor

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.utils.logging.Logger
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Response
import okio.Buffer
import java.io.IOException

/**
 * OkHttp interceptor for logging network requests and responses.
 *
 * It is installed in debug builds only (`NetworkModule.newClient`). A body is read for the log only
 * when its content type is text (see [isTextual]): a binary body, an image on the Coil client
 * included, is never touched, and a response body is peeked, so the one the caller reads is the
 * original.
 */
class LoggingInterceptor : Interceptor {
    companion object {
        private const val TAG = "NetworkLog"
        private const val MAX_BODY_LOG_SIZE = AppConstants.Logging.MAX_BODY_LOG_SIZE

        // Headers to exclude from logs for security
        private val SENSITIVE_HEADERS =
            setOf(
                "authorization",
                "x-auth-token",
                "x-api-key",
                "cookie",
                "set-cookie",
            )

        /** Whether a body of [contentType] is text a log line may carry: any text type, JSON, XML and form data. */
        fun isTextual(contentType: MediaType?): Boolean {
            contentType ?: return false
            val subtype = contentType.subtype.lowercase()
            return contentType.type.equals("text", ignoreCase = true) ||
                subtype == "json" ||
                subtype.endsWith("+json") ||
                subtype == "xml" ||
                subtype.endsWith("+xml") ||
                subtype == "x-www-form-urlencoded"
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val startTime = System.currentTimeMillis()

        // Log request
        Logger.d(TAG, "→ ${request.method} ${request.url}")

        // Log headers (excluding sensitive ones)
        request.headers.forEach { (name, value) ->
            if (name.lowercase() !in SENSITIVE_HEADERS) {
                Logger.v(TAG, "→ Header: $name: $value")
            } else {
                Logger.v(TAG, "→ Header: $name: [REDACTED]")
            }
        }

        // Log request body (if small enough)
        request.body?.takeIf { isTextual(it.contentType()) && !it.isOneShot() && !it.isDuplex() }?.let { body ->
            if (body.contentLength() > 0 && body.contentLength() < MAX_BODY_LOG_SIZE) {
                try {
                    val buffer = Buffer()
                    body.writeTo(buffer)
                    Logger.v(TAG, "→ Body: ${buffer.readUtf8()}")
                } catch (e: IOException) {
                    Logger.e(TAG, "→ Failed to log request body", e)
                }
            } else if (body.contentLength() >= MAX_BODY_LOG_SIZE) {
                Logger.v(TAG, "→ Body: [${body.contentLength()} bytes - too large to log]")
            }
        }

        // Execute request
        val response =
            try {
                chain.proceed(request)
            } catch (e: IOException) {
                val duration = System.currentTimeMillis() - startTime
                Logger.e(TAG, "← FAILED ${request.method} ${request.url} (${duration}ms)", e)
                throw e
            }

        val duration = System.currentTimeMillis() - startTime

        // Log response
        Logger.d(TAG, "← ${response.code} ${response.request.method} ${response.request.url} (${duration}ms)")

        // Log response headers (excluding sensitive ones)
        response.headers.forEach { (name, value) ->
            if (name.lowercase() !in SENSITIVE_HEADERS) {
                Logger.v(TAG, "← Header: $name: $value")
            } else {
                Logger.v(TAG, "← Header: $name: [REDACTED]")
            }
        }

        // Log response body (if small enough), peeked so the caller still reads the original
        response.body?.takeIf { isTextual(it.contentType()) }?.let { body ->
            val contentLength = body.contentLength()
            if (contentLength > 0 && contentLength < MAX_BODY_LOG_SIZE) {
                Logger.v(TAG, "← Body: ${response.peekBody(MAX_BODY_LOG_SIZE.toLong()).string()}")
            } else if (contentLength >= MAX_BODY_LOG_SIZE) {
                Logger.v(TAG, "← Body: [$contentLength bytes - too large to log]")
            }
        }

        // Log performance metrics for slow requests
        if (duration > AppConstants.Logging.PERFORMANCE_THRESHOLD_MS) {
            Logger.performance(TAG, "${request.method} ${request.url.encodedPath}", duration)
        }

        return response
    }
}
