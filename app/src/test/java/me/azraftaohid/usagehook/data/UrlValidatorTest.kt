package me.azraftaohid.usagehook.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlValidatorTest {

    @Test
    fun `enforces https by default and permits http only when allowInsecureHttp is true`() {
        assertTrue(UrlValidator.validateWebhookUrl("https://hooks.example.com/v1/usage", false).isValid)
        assertFalse(UrlValidator.validateWebhookUrl("http://192.168.1.10:8080/hook", false).isValid)
        assertTrue(UrlValidator.validateWebhookUrl("http://192.168.1.10:8080/hook", true).isValid)
        assertFalse(UrlValidator.validateWebhookUrl("ftp://example.com/hook", true).isValid)
    }

    @Test
    fun `rejects CRLF injection and reserved headers`() {
        assertFalse(UrlValidator.validateHeaderName("X-Test\r\nInjected").isValid)
        assertFalse(UrlValidator.validateHeaderValue("secret\r\nX-Evil: 1").isValid)
        assertFalse(UrlValidator.validateHeaderName("X-UsageHook-Delivery-Id").isValid)
        assertTrue(UrlValidator.validateHeaderName("Authorization").isValid)
        assertTrue(UrlValidator.validateHeaderValue("Bearer token_12345").isValid)
    }

    @Test
    fun `masks webhook URLs showing only scheme and host`() {
        assertEquals(
            "https://hooks.example.com/•••",
            UrlValidator.maskWebhookUrl("https://hooks.example.com/secret/path?token=abc")
        )
        assertEquals(
            "http://192.168.1.42:8080/•••",
            UrlValidator.maskWebhookUrl("http://192.168.1.42:8080/ingest")
        )
    }
}
