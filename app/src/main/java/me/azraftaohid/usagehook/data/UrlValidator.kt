package me.azraftaohid.usagehook.data

import java.net.URI
import java.net.URISyntaxException

sealed interface ValidationResult {
    data object Valid : ValidationResult
    data class Invalid(val reason: String) : ValidationResult

    val isValid: Boolean
        get() = this is Valid
}

object UrlValidator {

    const val MAX_CUSTOM_HEADERS = 5
    const val MAX_WEBHOOK_NAME_LENGTH = 64
    private const val MAX_HEADER_NAME_LENGTH = 128
    private const val MAX_HEADER_VALUE_LENGTH = 4096

    private val HEADER_NAME_REGEX = Regex("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+$")

    private val RESERVED_HEADERS = setOf(
        "host",
        "content-length",
        "content-type",
        "transfer-encoding",
        "connection",
        "x-usagehook-delivery-id"
    )

    fun validateWebhookUrl(rawUrl: String): ValidationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult.Invalid("Webhook URL cannot be empty.")
        }
        if (containsUnsafeControlChars(trimmed) || trimmed.any { it.isWhitespace() }) {
            return ValidationResult.Invalid("Webhook URL cannot contain whitespace or control characters.")
        }

        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return ValidationResult.Invalid("Enter a valid URL (e.g. https://hooks.example.com/usage).")
        }

        val scheme = uri.scheme?.lowercase()
            ?: return ValidationResult.Invalid("URL must start with https:// or http://.")

        if (scheme != "https" && scheme != "http") {
            return ValidationResult.Invalid("Only https:// or http:// URLs are supported.")
        }

        val host = uri.host
        if (host.isNullOrBlank()) {
            return ValidationResult.Invalid("Webhook URL must include a valid host.")
        }

        if (uri.port != -1 && (uri.port < 1 || uri.port > 65535)) {
            return ValidationResult.Invalid("Port number must be between 1 and 65535.")
        }

        return ValidationResult.Valid
    }

    fun isCleartextHttp(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        return try {
            URI(trimmed).scheme?.equals("http", ignoreCase = true) == true
        } catch (_: URISyntaxException) {
            trimmed.startsWith("http://", ignoreCase = true)
        }
    }

    fun validateWebhookName(rawName: String): ValidationResult {
        val name = rawName.trim()
        if (name.isEmpty()) {
            return ValidationResult.Invalid("Webhook name cannot be empty.")
        }
        if (name.length > MAX_WEBHOOK_NAME_LENGTH) {
            return ValidationResult.Invalid("Webhook name is too long (max $MAX_WEBHOOK_NAME_LENGTH characters).")
        }
        if (containsUnsafeControlChars(name)) {
            return ValidationResult.Invalid("Webhook name contains invalid control characters.")
        }
        return ValidationResult.Valid
    }

    fun validateHeaderName(rawName: String): ValidationResult {
        val name = rawName.trim()
        if (name.isEmpty()) {
            return ValidationResult.Invalid("Header name cannot be empty.")
        }
        if (name.length > MAX_HEADER_NAME_LENGTH) {
            return ValidationResult.Invalid("Header name is too long (max $MAX_HEADER_NAME_LENGTH characters).")
        }
        if (containsUnsafeControlChars(name)) {
            return ValidationResult.Invalid("Header name contains invalid control characters.")
        }
        if (!HEADER_NAME_REGEX.matches(name)) {
            return ValidationResult.Invalid("Header name may only contain standard HTTP token characters.")
        }
        if (name.lowercase() in RESERVED_HEADERS) {
            return ValidationResult.Invalid("'$name' is managed automatically and cannot be overridden.")
        }
        return ValidationResult.Valid
    }

    fun validateHeaderValue(rawValue: String): ValidationResult {
        val value = rawValue.trim()
        if (value.isEmpty()) {
            return ValidationResult.Invalid("Header value cannot be empty.")
        }
        if (value.length > MAX_HEADER_VALUE_LENGTH) {
            return ValidationResult.Invalid("Header value is too long (max $MAX_HEADER_VALUE_LENGTH characters).")
        }
        if (containsUnsafeControlChars(value)) {
            return ValidationResult.Invalid("Header value cannot contain line breaks or control characters.")
        }
        return ValidationResult.Valid
    }

    fun validateCustomHeader(
        header: CustomHeader,
        existingHeaders: List<CustomHeader> = emptyList()
    ): ValidationResult {
        val nameResult = validateHeaderName(header.name)
        if (nameResult is ValidationResult.Invalid) return nameResult

        val valueResult = validateHeaderValue(header.value)
        if (valueResult is ValidationResult.Invalid) return valueResult

        val normalizedName = header.name.trim().lowercase()
        if (existingHeaders.any { it.name.trim().lowercase() == normalizedName }) {
            return ValidationResult.Invalid("A header named '${header.name.trim()}' already exists.")
        }

        if (existingHeaders.size >= MAX_CUSTOM_HEADERS) {
            return ValidationResult.Invalid("Maximum of $MAX_CUSTOM_HEADERS custom headers allowed.")
        }

        return ValidationResult.Valid
    }

    fun maskWebhookUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return "•••"
            val host = uri.host ?: return "$scheme://•••"
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            "$scheme://$host$portPart/•••"
        } catch (_: URISyntaxException) {
            "•••"
        }
    }

    fun maskHeaderValue(value: String): String {
        if (value.isEmpty()) return ""
        return if (value.length >= 10) {
            "••••••••${value.takeLast(2)}"
        } else {
            "••••••••"
        }
    }

    private fun containsUnsafeControlChars(input: String): Boolean {
        for (ch in input) {
            val code = ch.code
            if (ch == '\r' || ch == '\n' || ch == '\u0000') return true
            if (code < 0x20 && ch != '\t') return true
            if (code == 0x7F) return true
        }
        return false
    }
}
