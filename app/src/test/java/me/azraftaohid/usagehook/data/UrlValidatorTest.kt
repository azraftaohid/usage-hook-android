package me.azraftaohid.usagehook.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlValidatorTest {

    @Test
    fun `accepts both https and http URLs for domains, LAN IPs, IPv6, and valid ports`() {
        val validUrls = listOf(
            "https://hooks.example.com/v1/usage",
            "https://n8n.example.com:8443/webhook/abc?token=123",
            "http://192.168.1.10:8080/hook",
            "http://localhost:3000/ingest",
            "http://[fd00::1]:8080/usage",
            "HTTPS://HOOKS.EXAMPLE.COM/UPPER"
        )
        for (url in validUrls) {
            assertTrue("Expected valid URL for '$url'", UrlValidator.validateWebhookUrl(url).isValid)
        }
    }

    @Test
    fun `rejects invalid schemes, blank URLs, whitespace, control characters, missing host, and invalid ports`() {
        val invalidInputs = listOf(
            "",
            "   ",
            "ftp://example.com/hook",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "hooks.example.com/no-scheme",
            "https://",
            "http://",
            "https:///only-path",
            "https://hooks.example.com/with space",
            "https://hooks.example.com/line\nbreak",
            "https://hooks.example.com/null\u0000byte",
            "https://hooks.example.com:0/hook",
            "https://hooks.example.com:99999/hook",
            "https://hooks.example.com:abc/hook"
        )

        for (raw in invalidInputs) {
            assertFalse("Expected invalid URL for '$raw'", UrlValidator.validateWebhookUrl(raw).isValid)
        }
    }

    @Test
    fun `detects cleartext http URLs accurately`() {
        assertTrue(UrlValidator.isCleartextHttp("http://192.168.1.10:8080/hook"))
        assertTrue(UrlValidator.isCleartextHttp("  HTTP://localhost/ingest "))
        assertFalse(UrlValidator.isCleartextHttp("https://hooks.example.com/usage"))
        assertFalse(UrlValidator.isCleartextHttp("HTTPS://hooks.example.com/usage"))
        assertFalse(UrlValidator.isCleartextHttp(""))
        assertFalse(UrlValidator.isCleartextHttp("   "))
    }

    @Test
    fun `validates webhook names for empty, length cap, and control chars`() {
        assertTrue(UrlValidator.validateWebhookName("Home Assistant").isValid)
        assertTrue(UrlValidator.validateWebhookName("A".repeat(UrlValidator.MAX_WEBHOOK_NAME_LENGTH)).isValid)

        assertFalse(UrlValidator.validateWebhookName("").isValid)
        assertFalse(UrlValidator.validateWebhookName("   ").isValid)
        assertFalse(UrlValidator.validateWebhookName("A".repeat(UrlValidator.MAX_WEBHOOK_NAME_LENGTH + 1)).isValid)
        assertFalse(UrlValidator.validateWebhookName("Bad\nName").isValid)
        assertFalse(UrlValidator.validateWebhookName("Bad\u0000Name").isValid)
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
