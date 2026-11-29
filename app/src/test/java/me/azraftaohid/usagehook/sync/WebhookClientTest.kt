package me.azraftaohid.usagehook.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebhookClientTest {

    @Test
    fun `classifies HTTP codes per exact matrix`() {
        val url = "https://hooks.example.com/secret-path?token=xyz"

        val ok = WebhookClient.classifyHttpResponse(204, 50L, null, url)
        assertTrue(ok is WebhookDeliveryResult.Success)
        assertEquals(204, (ok as WebhookDeliveryResult.Success).httpCode)

        val redirect = WebhookClient.classifyHttpResponse(302, 40L, "Found", url)
        assertTrue(redirect is WebhookDeliveryResult.PermanentFailure)
        assertEquals(
            "Unexpected redirect (HTTP 302) — update webhook URL to the final endpoint",
            (redirect as WebhookDeliveryResult.PermanentFailure).summary
        )

        for (retryCode in listOf(408, 429, 500, 502, 503)) {
            val res = WebhookClient.classifyHttpResponse(retryCode, 30L, "busy", url)
            assertTrue("Expected RetryableFailure for $retryCode", res is WebhookDeliveryResult.RetryableFailure)
        }

        for (permCode in listOf(400, 401, 403, 404, 422)) {
            val res = WebhookClient.classifyHttpResponse(permCode, 30L, "denied", url)
            assertTrue("Expected PermanentFailure for $permCode", res is WebhookDeliveryResult.PermanentFailure)
        }
    }

    @Test
    fun `scrubs configured webhook URL and truncates error snippets to 256 chars`() {
        val secretUrl = "https://hooks.example.com/ingest/super-secret?key=12345"
        val rawBody = "Failed posting to $secretUrl because " + "x".repeat(400)

        val sanitized = WebhookClient.sanitizeErrorSnippet(rawBody, secretUrl)
        assertFalse(sanitized.contains("super-secret"))
        assertFalse(sanitized.contains("key=12345"))
        assertTrue(sanitized.contains("[redacted-url]"))
        assertTrue(sanitized.length <= WebhookClient.MAX_ERROR_SNIPPET_LENGTH)
    }

    @Test
    fun `default OkHttpClient disables redirects and configures exact timeouts`() {
        val client = WebhookClient.buildDefaultClient()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(10_000, client.connectTimeoutMillis)
        assertEquals(15_000, client.readTimeoutMillis)
        assertEquals(15_000, client.writeTimeoutMillis)
        assertEquals(30_000, client.callTimeoutMillis)
    }
}
