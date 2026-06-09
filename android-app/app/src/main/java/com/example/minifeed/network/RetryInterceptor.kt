package com.example.minifeed.network

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * OkHttp application-layer retry interceptor.
 *
 * Retries on transient network errors (timeout, DNS failure, connection reset)
 * with linear backoff. Unlike [OkHttpClient.Builder.retryOnConnectionFailure],
 * this interceptor is explicit about which errors are retryable and logs each
 * attempt — useful for metrics and debugging in resource discovery and probing.
 *
 * Usage:
 * ```kotlin
 * OkHttpClient.Builder()
 *     .addInterceptor(RetryInterceptor(maxRetries = 2, backoffMs = 800L))
 *     .build()
 * ```
 */
class RetryInterceptor(
    private val maxRetries: Int = 2,
    private val backoffMs: Long = 800L
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        var attempt = 0
        var lastException: IOException? = null

        while (attempt <= maxRetries) {
            try {
                val response = chain.proceed(chain.request())
                if (response.isSuccessful || attempt >= maxRetries) {
                    return response
                }
                // Server errors (5xx) are retryable; client errors (4xx) are not
                if (response.code < 500) return response
                response.close()
            } catch (e: IOException) {
                lastException = e
                if (!isRetryable(e) || attempt >= maxRetries) throw e
            }

            attempt++
            if (attempt <= maxRetries) {
                Thread.sleep(backoffMs * attempt)
            }
        }

        throw lastException ?: IOException("Retry exhausted without response")
    }

    private fun isRetryable(e: IOException): Boolean {
        return e is SocketTimeoutException ||
            e is UnknownHostException ||
            e.message?.contains("reset", ignoreCase = true) == true ||
            e.message?.contains("refused", ignoreCase = true) == true ||
            e.message?.contains("EOF", ignoreCase = true) == true
    }
}
