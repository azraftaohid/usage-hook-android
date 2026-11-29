package me.azraftaohid.usagehook.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.azraftaohid.usagehook.BuildConfig
import me.azraftaohid.usagehook.data.CustomHeader
import me.azraftaohid.usagehook.data.UrlValidator
import me.azraftaohid.usagehook.data.ValidationResult
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

interface WebhookSender {
    suspend fun postJson(
        url: String,
        allowInsecureHttp: Boolean,
        deliveryId: String,
        customHeaders: List<CustomHeader>,
        jsonBody: String
    ): WebhookDeliveryResult
}

sealed interface WebhookDeliveryResult {
    val durationMs: Long

    data class Success(
        val httpCode: Int,
        override val durationMs: Long
    ) : WebhookDeliveryResult

    data class RetryableFailure(
        val httpCode: Int? = null,
        override val durationMs: Long,
        val summary: String
    ) : WebhookDeliveryResult

    data class PermanentFailure(
        val httpCode: Int? = null,
        override val durationMs: Long,
        val summary: String
    ) : WebhookDeliveryResult
}

class WebhookClient(
    private val okHttpClient: OkHttpClient = buildDefaultClient(),
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val monotonicNanos: () -> Long = System::nanoTime
) : WebhookSender {

    override suspend fun postJson(
        url: String,
        allowInsecureHttp: Boolean,
        deliveryId: String,
        customHeaders: List<CustomHeader>,
        jsonBody: String
    ): WebhookDeliveryResult = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        val urlValidation = UrlValidator.validateWebhookUrl(trimmedUrl, allowInsecureHttp)
        if (urlValidation is ValidationResult.Invalid) {
            return@withContext WebhookDeliveryResult.PermanentFailure(
                httpCode = null,
                durationMs = 0L,
                summary = sanitizeErrorSnippet(urlValidation.reason, trimmedUrl)
            )
        }

        val requestBuilder = try {
            Request.Builder()
                .url(trimmedUrl)
                .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", JSON_CONTENT_TYPE_HEADER)
                .header("Accept", "application/json")
                .header("User-Agent", "UsageHook/$appVersion")
                .header(DELIVERY_ID_HEADER, deliveryId)
        } catch (_: IllegalArgumentException) {
            return@withContext WebhookDeliveryResult.PermanentFailure(
                httpCode = null,
                durationMs = 0L,
                summary = "Invalid webhook URL."
            )
        }

        for (header in customHeaders) {
            val nameResult = UrlValidator.validateHeaderName(header.name)
            val valueResult = UrlValidator.validateHeaderValue(header.value)
            if (nameResult is ValidationResult.Invalid || valueResult is ValidationResult.Invalid) {
                return@withContext WebhookDeliveryResult.PermanentFailure(
                    httpCode = null,
                    durationMs = 0L,
                    summary = "Invalid custom HTTP header configuration."
                )
            }
            try {
                requestBuilder.header(header.name.trim(), header.value.trim())
            } catch (_: IllegalArgumentException) {
                return@withContext WebhookDeliveryResult.PermanentFailure(
                    httpCode = null,
                    durationMs = 0L,
                    summary = "Rejected invalid custom header."
                )
            }
        }

        val startedNanos = monotonicNanos()
        try {
            okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                val durationMs = elapsedMillis(startedNanos)
                val code = response.code
                val rawSnippet = if (code !in 200..299) {
                    runCatching { response.peekBody(MAX_ERROR_BODY_READ_BYTES).string() }.getOrNull()
                } else {
                    null
                }
                classifyHttpResponse(
                    code = code,
                    durationMs = durationMs,
                    rawBodySnippet = rawSnippet,
                    webhookUrl = trimmedUrl
                )
            }
        } catch (e: UnknownHostException) {
            val durationMs = elapsedMillis(startedNanos)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = "Could not resolve webhook host (DNS error)."
            )
        } catch (e: SocketTimeoutException) {
            val durationMs = elapsedMillis(startedNanos)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = "Connection timed out waiting for endpoint."
            )
        } catch (e: ConnectException) {
            val durationMs = elapsedMillis(startedNanos)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = "Failed to connect to webhook endpoint."
            )
        } catch (e: SSLException) {
            val durationMs = elapsedMillis(startedNanos)
            val detail = sanitizeErrorSnippet(e.message, trimmedUrl)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = if (detail.isNotBlank()) {
                    truncateSnippet("TLS/SSL error: $detail")
                } else {
                    "TLS/SSL handshake failed."
                }
            )
        } catch (e: IOException) {
            val durationMs = elapsedMillis(startedNanos)
            val detail = sanitizeErrorSnippet(e.message, trimmedUrl)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = if (detail.isNotBlank()) {
                    truncateSnippet("Network error: $detail")
                } else {
                    "Network I/O error during webhook delivery."
                }
            )
        }
    }

    private fun elapsedMillis(startedNanos: Long): Long {
        return TimeUnit.NANOSECONDS.toMillis((monotonicNanos() - startedNanos).coerceAtLeast(0L))
    }

    companion object {
        const val DELIVERY_ID_HEADER = "X-UsageHook-Delivery-Id"
        const val MAX_ERROR_SNIPPET_LENGTH = 256
        private const val MAX_ERROR_BODY_READ_BYTES = 2048L
        private const val JSON_CONTENT_TYPE_HEADER = "application/json; charset=utf-8"
        private val JSON_MEDIA_TYPE = JSON_CONTENT_TYPE_HEADER.toMediaType()

        internal fun classifyHttpResponse(
            code: Int,
            durationMs: Long,
            rawBodySnippet: String?,
            webhookUrl: String
        ): WebhookDeliveryResult {
            val cleanBody = sanitizeErrorSnippet(rawBodySnippet, webhookUrl)
            return when (code) {
                in 200..299 -> {
                    WebhookDeliveryResult.Success(
                        httpCode = code,
                        durationMs = durationMs
                    )
                }
                in 300..399 -> {
                    WebhookDeliveryResult.PermanentFailure(
                        httpCode = code,
                        durationMs = durationMs,
                        summary = "Unexpected redirect (HTTP $code) — update webhook URL to the final endpoint"
                    )
                }
                408, 429, in 500..599 -> {
                    val base = "Server returned HTTP $code"
                    val summary = if (cleanBody.isNotBlank()) {
                        truncateSnippet("$base: $cleanBody")
                    } else {
                        "$base."
                    }
                    WebhookDeliveryResult.RetryableFailure(
                        httpCode = code,
                        durationMs = durationMs,
                        summary = summary
                    )
                }
                else -> {
                    val base = "Endpoint rejected request (HTTP $code)"
                    val summary = if (cleanBody.isNotBlank()) {
                        truncateSnippet("$base: $cleanBody")
                    } else {
                        "$base."
                    }
                    WebhookDeliveryResult.PermanentFailure(
                        httpCode = code,
                        durationMs = durationMs,
                        summary = summary
                    )
                }
            }
        }

        internal fun sanitizeErrorSnippet(raw: String?, webhookUrl: String): String {
            if (raw.isNullOrBlank()) return ""
            var scrubbed = raw
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()

            val normalizedUrl = webhookUrl.trim()
            if (normalizedUrl.isNotEmpty()) {
                scrubbed = scrubbed.replace(normalizedUrl, "[redacted-url]", ignoreCase = true)
                val withoutQuery = normalizedUrl.substringBefore('?').substringBefore('#')
                if (withoutQuery.length > 8 && withoutQuery != normalizedUrl) {
                    scrubbed = scrubbed.replace(withoutQuery, "[redacted-url]", ignoreCase = true)
                }
                val parsedUri = runCatching { URI(normalizedUrl) }.getOrNull()
                if (parsedUri != null) {
                    val userInfo = parsedUri.rawUserInfo
                    if (!userInfo.isNullOrBlank()) {
                        scrubbed = scrubbed.replace(userInfo, "[redacted]", ignoreCase = false)
                    }
                    val rawQuery = parsedUri.rawQuery
                    if (!rawQuery.isNullOrBlank()) {
                        scrubbed = scrubbed.replace(rawQuery, "[redacted-query]", ignoreCase = false)
                    }
                    val rawPath = parsedUri.rawPath
                    if (!rawPath.isNullOrBlank() && rawPath.length > 1) {
                        scrubbed = scrubbed.replace(rawPath, "/[redacted-path]", ignoreCase = false)
                    }
                }
            }
            return truncateSnippet(scrubbed)
        }

        private fun truncateSnippet(text: String): String {
            return if (text.length > MAX_ERROR_SNIPPET_LENGTH) {
                text.take(MAX_ERROR_SNIPPET_LENGTH - 1) + "…"
            } else {
                text
            }
        }

        fun buildDefaultClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
