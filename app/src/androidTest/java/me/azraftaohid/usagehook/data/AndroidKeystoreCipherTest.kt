package me.azraftaohid.usagehook.data

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AndroidKeystoreCipherTest {

    private lateinit var testKeyAlias: String
    private lateinit var cipher: AndroidKeystoreCipher

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        testKeyAlias = "usage_hook_test_cipher_key_${UUID.randomUUID()}"
        cipher = AndroidKeystoreCipher(keyAlias = testKeyAlias)
    }

    @After
    fun tearDown() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(testKeyAlias)) {
                keyStore.deleteEntry(testKeyAlias)
            }
        }
    }

    @Test
    fun roundTripEncryptDecryptPreservesWebhookCredentialsWithUnicodeAndSpecialChars() {
        val secrets = mapOf(
            "webhook-1" to WebhookSecret(
                url = "https://hooks.example.com:8443/ingest/日本語?token=abc%20123&k=v+1/2=3#frag",
                headers = listOf(
                    CustomHeader("Authorization", "Bearer tok_+/=123-🚀"),
                    CustomHeader("X-Device-Note", "Pixel 日本語テスト")
                )
            )
        )
        val plaintextJson = json.encodeToString(secrets)

        val encrypted = cipher.encrypt(plaintextJson)
        assertNotEquals(plaintextJson, encrypted)
        assertFalse(encrypted.contains("hooks.example.com"))
        assertFalse(encrypted.contains("tok_+/=123"))

        val decryptedJson = cipher.decrypt(encrypted)
        assertEquals(plaintextJson, decryptedJson)
        assertEquals(secrets, json.decodeFromString<Map<String, WebhookSecret>>(decryptedJson))
    }

    @Test
    fun encryptingSamePlaintextTwiceProducesDistinctCiphertextsAndRandomGcmIvs() {
        val plaintext = json.encodeToString(
            mapOf(
                "webhook-1" to WebhookSecret(
                    url = "https://hooks.example.com/usage",
                    headers = listOf(CustomHeader("X-API-Key", "secret-token"))
                )
            )
        )

        val firstCiphertext = cipher.encrypt(plaintext)
        val secondCiphertext = cipher.encrypt(plaintext)

        assertNotEquals(firstCiphertext, secondCiphertext)

        val firstIv = Base64.decode(firstCiphertext, Base64.NO_WRAP).copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val secondIv = Base64.decode(secondCiphertext, Base64.NO_WRAP).copyOfRange(0, GCM_IV_LENGTH_BYTES)
        assertFalse(firstIv.contentEquals(secondIv))

        assertEquals(plaintext, cipher.decrypt(firstCiphertext))
        assertEquals(plaintext, cipher.decrypt(secondCiphertext))
    }

    @Test
    fun bitFlippingIvPayloadOrGcmTagThrowsGeneralSecurityException() {
        val plaintext = """{"webhookUrl":"https://hooks.example.com/usage","headers":[]}"""
        val originalBytes = Base64.decode(cipher.encrypt(plaintext), Base64.NO_WRAP)
        assertTrue(originalBytes.size > GCM_IV_LENGTH_BYTES + 16)

        val indicesToTamper = listOf(
            0, // 12-byte GCM IV
            GCM_IV_LENGTH_BYTES, // encrypted payload byte
            originalBytes.lastIndex // 16-byte GCM authentication tag
        )

        for (index in indicesToTamper) {
            val tamperedBytes = originalBytes.copyOf()
            tamperedBytes[index] = (tamperedBytes[index].toInt() xor 0x01).toByte()
            val tamperedEncoded = Base64.encodeToString(tamperedBytes, Base64.NO_WRAP)
            assertThrowsGeneralSecurityException {
                cipher.decrypt(tamperedEncoded)
            }
        }
    }

    @Test
    fun malformedBase64AndTruncatedPayloadsThrowGeneralSecurityException() {
        // Ensure the key exists in AndroidKeyStore so truncated payloads reach GCM tag verification.
        cipher.encrypt("""{"webhookUrl":"https://hooks.example.com/seed","headers":[]}""")

        assertThrowsGeneralSecurityException { cipher.decrypt("!!!not-valid-base64!!!") }
        assertThrowsGeneralSecurityException { cipher.decrypt("") }

        for (length in listOf(0, 11, 12, 20)) {
            val encoded = Base64.encodeToString(ByteArray(length) { 0x2A }, Base64.NO_WRAP)
            assertThrowsGeneralSecurityException { cipher.decrypt(encoded) }
        }
    }

    @Test
    fun resetKeyDeletesKeystoreEntryAndInvalidatesPreviouslyEncryptedData() {
        val plaintext = """{"webhookUrl":"https://hooks.example.com/reset","headers":[]}"""
        val encrypted = cipher.encrypt(plaintext)

        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        assertTrue(keyStore.containsAlias(testKeyAlias))

        cipher.resetKey()

        keyStore.load(null)
        assertFalse(keyStore.containsAlias(testKeyAlias))
        assertThrowsGeneralSecurityException { cipher.decrypt(encrypted) }

        val freshEncrypted = cipher.encrypt(plaintext)
        assertEquals(plaintext, cipher.decrypt(freshEncrypted))
    }

    private fun assertThrowsGeneralSecurityException(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: GeneralSecurityException) {
            threw = true
        }
        assertTrue("Expected GeneralSecurityException to be thrown", threw)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val GCM_IV_LENGTH_BYTES = 12
    }
}
