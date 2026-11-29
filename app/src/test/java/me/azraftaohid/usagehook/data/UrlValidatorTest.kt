package me.azraftaohid.usagehook.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlValidatorTest {

    @Test
    fun `accepts https by default and enforces allowInsecureHttp toggle for http`() {
        assertTrue(UrlValidator.validateWebhookUrl("https://hooks.example.com/v1/usage", false).isValid)
        assertTrue(UrlValidator.validateWebhookUrl("https://n8n.example.com:8443/webhook/abc", true).isValid)

        assertFalse(UrlValidator.validateWebhookUrl("http://192.168.1.10:8080/hook", false).isValid)
        assertTrue(UrlValidator.validateWebhookUrl("http://192.168.1.10:8080/hook", true).isValid)
    }

    @Test
    fun `rejects invalid schemes, blank URLs, whitespace, missing host, and out-of-range ports`() {
        val invalidInputs = listOf(
            "",
            "   ",
            "ftp://example.com/hook",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://",
            "https:///only-path",
            "https://hooks.example.com/with space",
            "https://hooks.example.com/line\nbreak",
            "https://hooks.example.com:99999/hook"
        )

        for (raw in invalidInputs) {
            assertFalse("Expected invalid URL for '$raw'", UrlValidator.validateWebhookUrl(raw, allowInsecureHttp = true).isValid)
        }
    }

    @Test
    fun `masks webhook URLs showing only scheme, host, and port without leaking path, query, fragment, or userinfo`() {
        assertEquals(
            "https://n8n.example.com:8443/•••",
            UrlValidator.maskWebhookUrl("https://n8n.example.com:8443/webhook/secret-token?k=1")
        )

        val maskedWithUserInfo = UrlValidator.maskWebhookUrl(
            "https://user:supersecret@n8n.example.com:8443/webhook/secret-token?k=1#frag"
        )
        assertEquals("https://n8n.example.com:8443/•••", maskedWithUserInfo)
        assertFalse(maskedWithUserInfo.contains("user"))
        assertFalse(maskedWithUserInfo.contains("supersecret"))
        assertFalse(maskedWithUserInfo.contains("secret-token"))
        assertFalse(maskedWithUserInfo.contains("k=1"))
        assertFalse(maskedWithUserInfo.contains("frag"))

        assertEquals(
            "http://192.168.1.42/•••",
            UrlValidator.maskWebhookUrl("http://192.168.1.42/ingest")
        )
    }

    @Test
    fun `validates custom headers for max 5 count, blank fields, CRLF injection, duplicates, and reserved names`() {
        val existingFour = (1..4).map { CustomHeader("X-Header-$it", "val-$it") }
        assertTrue(
            UrlValidator.validateCustomHeader(
                CustomHeader("X-Header-5", "val-5"),
                existingFour
            ).isValid
        )

        val existingFive = (1..5).map { CustomHeader("X-Header-$it", "val-$it") }
        assertFalse(
            UrlValidator.validateCustomHeader(
                CustomHeader("X-Header-6", "val-6"),
                existingFive
            ).isValid
        )

        assertFalse(UrlValidator.validateHeaderName("").isValid)
        assertFalse(UrlValidator.validateHeaderName("   ").isValid)
        assertFalse(UrlValidator.validateHeaderValue("").isValid)
        assertFalse(UrlValidator.validateHeaderValue("   ").isValid)

        assertFalse(UrlValidator.validateHeaderName("X-Test\r\nInjected").isValid)
        assertFalse(UrlValidator.validateHeaderName("X-Test\nInjected").isValid)
        assertFalse(UrlValidator.validateHeaderValue("secret\r\nX-Evil: 1").isValid)
        assertFalse(UrlValidator.validateHeaderValue("secret\u0000null").isValid)

        for (reserved in listOf("Host", "host", "Content-Length", "content-length", "Content-Type", "Transfer-Encoding", "Connection", "X-UsageHook-Delivery-Id")) {
            assertFalse("Expected reserved header '$reserved' to be rejected", UrlValidator.validateHeaderName(reserved).isValid)
        }

        assertFalse(
            UrlValidator.validateCustomHeader(
                CustomHeader("x-header-1", "another"),
                existingFour
            ).isValid
        )
    }
}
