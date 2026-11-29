package me.azraftaohid.usagehook.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Pure-JVM AES-GCM implementation mimicking AndroidKeystoreCipher so persisted DataStore bytes
     * are genuinely encrypted on disk without Robolectric or Android Keystore runtime.
     */
    private class AesGcmFakeCipher(var failDecrypt: Boolean = false) : CredentialCipher {
        private val random = SecureRandom()
        private var keySpec = newKey()

        override fun encrypt(plaintext: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            return Base64.getEncoder().encodeToString(combined)
        }

        override fun decrypt(ciphertext: String): String {
            if (failDecrypt) throw GeneralSecurityException("Simulated Keystore key invalidation")
            val combined = Base64.getDecoder().decode(ciphertext)
            if (combined.size <= 12) throw GeneralSecurityException("Truncated ciphertext")
            val iv = combined.copyOfRange(0, 12)
            val payload = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
            return String(cipher.doFinal(payload), StandardCharsets.UTF_8)
        }

        override fun resetKey() {
            failDecrypt = false
            keySpec = newKey()
        }

        private fun newKey(): SecretKeySpec {
            val raw = ByteArray(32).also { random.nextBytes(it) }
            return SecretKeySpec(raw, "AES")
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun `encrypts credentials into single blob and never stores plaintext URL or header secret on disk`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_encrypted.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        val secretUrl = "https://hooks.example.com/ingest/super-secret-path?token=xyz987"
        val secretHeaderValue = "Bearer very_secret_api_token_42"

        repo.saveWebhookUrl(secretUrl)
        repo.saveHeaders(listOf(CustomHeader("X-API-Key", secretHeaderValue)))

        val loaded = repo.settingsFlow.first()
        assertEquals(secretUrl, loaded.credentials.webhookUrl)
        assertEquals(listOf(CustomHeader("X-API-Key", secretHeaderValue)), loaded.credentials.headers)
        assertFalse(loaded.credentialsCorrupted)

        val rawDiskText = file.readBytes().toString(StandardCharsets.ISO_8859_1)
        assertFalse("Plaintext URL leaked to DataStore file", rawDiskText.contains("hooks.example.com"))
        assertFalse("Plaintext path leaked to DataStore file", rawDiskText.contains("super-secret-path"))
        assertFalse("Plaintext header secret leaked to DataStore file", rawDiskText.contains(secretHeaderValue))
    }

    @Test
    fun `GeneralSecurityException clears unreadable credentials, emits credentialsCorrupted, and recovers on resave`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_corrupt.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val cipher = AesGcmFakeCipher()
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = cipher,
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        repo.setDeviceLabel("My Phone")
        repo.setSyncInterval(SyncInterval.SIX_HOURS)
        repo.saveWebhookUrl("https://hooks.example.com/usage")
        repo.saveHeaders(listOf(CustomHeader("Authorization", "Bearer old-token")))

        cipher.failDecrypt = true

        val corrupted = repo.settingsFlow.first()
        assertTrue(corrupted.credentialsCorrupted)
        assertEquals("", corrupted.credentials.webhookUrl)
        assertTrue(corrupted.credentials.headers.isEmpty())
        assertEquals("My Phone", corrupted.deviceLabel)
        assertEquals(SyncInterval.SIX_HOURS, corrupted.syncInterval)

        cipher.failDecrypt = false
        assertTrue(repo.settingsFlow.first().credentialsCorrupted)

        repo.saveWebhookUrl("https://hooks.example.com/new")
        val recovered = repo.settingsFlow.first()
        assertFalse(recovered.credentialsCorrupted)
        assertEquals("https://hooks.example.com/new", recovered.credentials.webhookUrl)
    }

    @Test
    fun `changing webhook URL resets lastFinalizedDate while saving identical URL preserves it`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_url_change.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        repo.saveWebhookUrl("https://first.example.com/hook")
        repo.recordSyncOutcome(
            entry = DeliveryLogEntry(
                id = "id-1",
                timestampMs = 1_000L,
                trigger = SyncTrigger.MANUAL,
                success = true,
                httpCode = 200
            ),
            newLastFinalizedDate = "2026-11-28",
            syncedAtMs = 1_000L
        )
        assertEquals("2026-11-28", repo.settingsFlow.first().lastFinalizedDate)

        repo.saveWebhookUrl("https://first.example.com/hook")
        assertEquals("2026-11-28", repo.settingsFlow.first().lastFinalizedDate)

        repo.saveWebhookUrl("https://second.example.com/hook")
        val updated = repo.settingsFlow.first()
        assertEquals("https://second.example.com/hook", updated.credentials.webhookUrl)
        assertNull(updated.lastFinalizedDate)
    }

    @Test
    fun `recordSyncOutcome updates watermark monotonically and enforces 20-entry delivery log ring buffer`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_ring_buffer.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        for (i in 1..25) {
            repo.recordSyncOutcome(
                entry = DeliveryLogEntry(
                    id = "entry-$i",
                    timestampMs = i * 1_000L,
                    trigger = SyncTrigger.SCHEDULED,
                    success = true,
                    httpCode = 200,
                    daysSent = 1,
                    message = "Delivered #$i"
                ),
                newLastFinalizedDate = if (i <= 20) "2026-11-25" else "2026-11-20",
                syncedAtMs = i * 1_000L
            )
        }

        val state = repo.settingsFlow.first()
        assertEquals(SettingsRepository.MAX_LOG_ENTRIES, state.deliveryLogs.size)
        assertEquals("entry-25", state.deliveryLogs.first().id)
        assertEquals("entry-6", state.deliveryLogs.last().id)
        // Older date ("2026-11-20") must not regress watermark ("2026-11-25")
        assertEquals("2026-11-25", state.lastFinalizedDate)
        assertEquals(25_000L, state.lastSyncedAtMs)
    }

    @Test
    fun `ensureInitialized generates a valid persistent deviceId`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_device_id.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val cipher = AesGcmFakeCipher()

        val repo1 = SettingsRepository(
            dataStore = dataStore,
            cipher = cipher,
            json = json,
            defaultDeviceLabel = "Pixel 9"
        )
        val firstSettings = repo1.getCurrentSettings()
        assertTrue(firstSettings.deviceId.isNotBlank())
        val parsedUuid = UUID.fromString(firstSettings.deviceId)
        assertNotEquals("", parsedUuid.toString())
        assertEquals("Pixel 9", firstSettings.deviceLabel)

        // Calling ensureInitialized again or creating a new repository against the same DataStore keeps the same ID
        repo1.ensureInitialized()
        val repo2 = SettingsRepository(
            dataStore = dataStore,
            cipher = cipher,
            json = json,
            defaultDeviceLabel = "Other Label"
        )
        val secondSettings = repo2.getCurrentSettings()
        assertEquals(firstSettings.deviceId, secondSettings.deviceId)
        assertEquals("Pixel 9", secondSettings.deviceLabel)
    }
}
