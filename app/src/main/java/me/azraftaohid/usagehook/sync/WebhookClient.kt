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
        deliveryId: String,
        customHeaders: List<CustomHeader>,
        jsonBody: String,
        allConfiguredUrls: Collection<String> = emptyList()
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
        deliveryId: String,
        customHeaders: List<CustomHeader>,
        jsonBody: String,
        allConfiguredUrls: Collection<String>
    ): WebhookDeliveryResult = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        val urlsToScrub = buildList {
            if (trimmedUrl.isNotEmpty()) add(trimmedUrl)
            addAll(allConfiguredUrls)
        }

        val urlValidation = UrlValidator.validateWebhookUrl(trimmedUrl)
        if (urlValidation is ValidationResult.Invalid) {
            return@withContext WebhookDeliveryResult.PermanentFailure(
                httpCode = null,
                durationMs = 0L,
                summary = sanitizeErrorSnippet(urlValidation.reason, urlsToScrub)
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
                    urlsToScrub = urlsToScrub
                )
            }
        } catch (_: UnknownHostException) {
            val durationMs = elapsedMillis(startedNanos)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = "Could not resolve webhook host (DNS error)."
            )
        } catch (_: SocketTimeoutException) {
            val durationMs = elapsedMillis(startedNanos)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = "Connection timed out waiting for endpoint."
            )
        } catch (_: ConnectException) {
            val durationMs = elapsedMillis(startedNanos)
            WebhookDeliveryResult.RetryableFailure(
                httpCode = null,
                durationMs = durationMs,
                summary = "Failed to connect to webhook endpoint."
            )
        } catch (e: SSLException) {
            val durationMs = elapsedMillis(startedNanos)
            val detail = sanitizeErrorSnippet(e.message, urlsToScrub)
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
            val detail = sanitizeErrorSnippet(e.message, urlsToScrub)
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
            urlsToScrub: Collection<String>
        ): WebhookDeliveryResult {
            val cleanBody = sanitizeErrorSnippet(rawBodySnippet, urlsToScrub)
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

        internal fun sanitizeErrorSnippet(raw: String?, urlsToScrub: Collection<String>): String {
            if (raw.isNullOrBlank()) return ""
            var scrubbed = raw
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()

            val normalizedUrls = urlsToScrub
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

            if (normalizedUrls.isEmpty()) {
                return truncateSnippet(scrubbed)
            }

            val parsedUris = normalizedUrls.mapNotNull { url ->
                runCatching { URI(url) }.getOrNull()
            }

            // Pass 1: Full URLs (longest first)
            val fullUrlCandidates = buildList {
                for (url in normalizedUrls) {
                    add(url)
                    val withoutFragment = url.substringBefore('#')
                    if (withoutFragment.length > 8 && withoutFragment != url) {
                        add(withoutFragment)
                    }
                    val withoutQuery = withoutFragment.substringBefore('?')
                    if (withoutQuery.length > 8 && withoutQuery != withoutFragment) {
                        add(withoutQuery)
                    }
                }
            }.distinct().sortedByDescending { it.length }

            for (candidate in fullUrlCandidates) {
                scrubbed = scrubbed.replace(candidate, "[redacted-url]", ignoreCase = true)
            }

            // Pass 2: UserInfo (longest first)
            val userInfoCandidates = buildList {
                for (uri in parsedUris) {
                    uri.rawUserInfo?.takeIf { it.isNotBlank() }?.let { add(it) }
                    uri.userInfo?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }.distinct().sortedByDescending { it.length }

            for (candidate in userInfoCandidates) {
                scrubbed = scrubbed.replace(candidate, "[redacted]", ignoreCase = false)
            }

            // Pass 3: Queries and >=4-char query segments (longest first)
            val queryCandidates = buildList {
                for (uri in parsedUris) {
                    val rawQuery = uri.rawQuery
                    if (!rawQuery.isNullOrBlank()) {
                        add(rawQuery)
                        for (segment in rawQuery.split('&')) {
                            if (segment.length >= 4) {
                                add(segment)
                            }
                        }
                    }
                    uri.query?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }.distinct().sortedByDescending { it.length }

            for (candidate in queryCandidates) {
                scrubbed = scrubbed.replace(candidate, "[redacted-query]", ignoreCase = false)
            }

            // Pass 4: Paths (longest first, skip single-char "/")
            val pathCandidates = buildList {
                for (uri in parsedUris) {
                    uri.rawPath?.takeIf { it.isNotBlank() && it.length > 1 }?.let { add(it) }
                    uri.path?.takeIf { it.isNotBlank() && it.length > 1 }?.let { add(it) }
                }
            }.distinct().sortedByDescending { it.length }

            for (candidate in pathCandidates) {
                scrubbed = scrubbed.replace(candidate, "/[redacted-path]", ignoreCase = false)
            }

            // Pass 5: Hosts & host:port (longest first)
            val hostCandidates = buildList {
                for (uri in parsedUris) {
                    val host = uri.host?.takeIf { it.isNotBlank() } ?: continue
                    if (uri.port != -1) {
                        add("$host:${uri.port}")
                    }
                    add(host)
                    if (host.startsWith("[") && host.endsWith("]") && host.length > 2) {
                        add(host.substring(1, host.length - 1))
                    }
                }
            }.distinct().sortedByDescending { it.length }

            for (candidate in hostCandidates) {
                scrubbed = scrubbed.replace(candidate, "[redacted-host]", ignoreCase = true)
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
