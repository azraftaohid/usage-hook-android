package me.azraftaohid.usagehook.ui.webhooks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebhookEditorSheetTest {

    @Test
    fun `new webhook with http URL shows cleartext warning`() {
        assertTrue(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = null,
                currentUrl = "http://192.168.1.50:8080/usage"
            )
        )
    }

    @Test
    fun `new webhook with https or blank URL does not show cleartext warning`() {
        assertFalse(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = null,
                currentUrl = "https://hooks.example.com/usage"
            )
        )
        assertFalse(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = null,
                currentUrl = ""
            )
        )
        assertFalse(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = null,
                currentUrl = "   "
            )
        )
    }

    @Test
    fun `editing existing http webhook with unchanged URL does not re-warn`() {
        assertFalse(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = "http://192.168.1.50:8080/usage",
                currentUrl = "http://192.168.1.50:8080/usage"
            )
        )
        assertFalse(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = "http://192.168.1.50:8080/usage",
                currentUrl = "  http://192.168.1.50:8080/usage  "
            )
        )
    }

    @Test
    fun `editing existing https webhook and changing URL to http shows cleartext warning`() {
        assertTrue(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = "https://hooks.example.com/usage",
                currentUrl = "http://192.168.1.50:8080/usage"
            )
        )
    }

    @Test
    fun `editing existing http webhook and changing URL to a different http URL shows cleartext warning`() {
        assertTrue(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = "http://192.168.1.50:8080/usage",
                currentUrl = "http://192.168.1.99:8080/usage"
            )
        )
    }

    @Test
    fun `editing existing http webhook and upgrading URL to https does not show cleartext warning`() {
        assertFalse(
            shouldShowCleartextHttpWarning(
                editingWebhookUrl = "http://192.168.1.50:8080/usage",
                currentUrl = "https://hooks.example.com/usage"
            )
        )
    }
}
