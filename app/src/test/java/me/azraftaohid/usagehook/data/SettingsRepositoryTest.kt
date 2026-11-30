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
import javax.crypto.AEADBadTagException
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
    private class AesGcmFakeCipher(var decryptFailure: GeneralSecurityException? = null) : CredentialCipher {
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
            decryptFailure?.let { throw it }
            val combined = Base64.getDecoder().decode(ciphertext)
            if (combined.size <= 12) throw GeneralSecurityException("Truncated ciphertext")
            val iv = combined.copyOfRange(0, 12)
            val payload = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
            return String(cipher.doFinal(payload), StandardCharsets.UTF_8)
        }

        override fun resetKey() {
            decryptFailure = null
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
    fun `encrypts multi-webhook secrets into single blob and never stores plaintext URLs or header secrets on disk`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_multi_encrypted.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        val secretUrl1 = "https://hooks.example.com/ingest/super-secret-path?token=xyz987"
        val secretHeader1 = "Bearer very_secret_api_token_42"
        val secretUrl2 = "http://192.168.1.55:8080/lan/private-endpoint?key=lansecret"
        val secretHeader2 = "local_lan_token_99"

        val id1 = repo.upsertWebhook(
            name = "Prod Hook",
            url = secretUrl1,
            headers = listOf(CustomHeader("X-API-Key", secretHeader1))
        )
        val id2 = repo.upsertWebhook(
            name = "Home Server",
            url = secretUrl2,
            headers = listOf(CustomHeader("Authorization", secretHeader2))
        )

        val loaded = repo.settingsFlow.first()
        assertFalse(loaded.credentialsCorrupted)
        assertEquals(2, loaded.webhooks.size)

        val hook1 = loaded.webhooks.first { it.id == id1 }
        assertEquals("Prod Hook", hook1.name)
        assertEquals(secretUrl1, hook1.url)
        assertFalse(hook1.isCleartextHttp)
        assertEquals(listOf(CustomHeader("X-API-Key", secretHeader1)), hook1.headers)

        val hook2 = loaded.webhooks.first { it.id == id2 }
        assertEquals("Home Server", hook2.name)
        assertEquals(secretUrl2, hook2.url)
        assertTrue(hook2.isCleartextHttp)
        assertEquals(listOf(CustomHeader("Authorization", secretHeader2)), hook2.headers)

        val rawDiskText = file.readBytes().toString(StandardCharsets.ISO_8859_1)
        assertFalse("Plaintext URL 1 host leaked", rawDiskText.contains("hooks.example.com"))
        assertFalse("Plaintext URL 1 path leaked", rawDiskText.contains("super-secret-path"))
        assertFalse("Plaintext URL 1 query leaked", rawDiskText.contains("xyz987"))
        assertFalse("Plaintext header 1 leaked", rawDiskText.contains(secretHeader1))
        assertFalse("Plaintext URL 2 host leaked", rawDiskText.contains("192.168.1.55"))
        assertFalse("Plaintext URL 2 path leaked", rawDiskText.contains("private-endpoint"))
        assertFalse("Plaintext header 2 leaked", rawDiskText.contains(secretHeader2))
    }

    @Test
    fun `editing webhook URL resets only that webhook watermark while preserving other webhooks`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_per_webhook_watermark.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        val idA = repo.upsertWebhook(name = "Hook A", url = "https://a.example.com/v1")
        val idB = repo.upsertWebhook(name = "Hook B", url = "https://b.example.com/v1")

        repo.recordWebhookDelivery(
            webhookId = idA,
            entry = sampleLog(id = "log-a", webhookId = idA, webhookName = "Hook A"),
            newLastFinalizedDate = "2026-11-28",
            syncedAtMs = 1_000L
        )
        repo.recordWebhookDelivery(
            webhookId = idB,
            entry = sampleLog(id = "log-b", webhookId = idB, webhookName = "Hook B"),
            newLastFinalizedDate = "2026-11-29",
            syncedAtMs = 2_000L
        )

        // Updating Hook A's name and headers with identical URL preserves Hook A's watermark
        repo.upsertWebhook(
            id = idA,
            name = "Hook A Renamed",
            url = "https://a.example.com/v1",
            headers = listOf(CustomHeader("X-Env", "prod"))
        )
        val afterMetadataEdit = repo.settingsFlow.first()
        assertEquals("2026-11-28", afterMetadataEdit.webhooks.first { it.id == idA }.lastFinalizedDate)
        assertEquals("Hook A Renamed", afterMetadataEdit.webhooks.first { it.id == idA }.name)
        assertEquals("2026-11-29", afterMetadataEdit.webhooks.first { it.id == idB }.lastFinalizedDate)

        // Changing Hook A's URL resets ONLY Hook A's watermark; Hook B stays at 2026-11-29
        repo.upsertWebhook(
            id = idA,
            name = "Hook A Renamed",
            url = "https://a.example.com/v2",
            headers = listOf(CustomHeader("X-Env", "prod"))
        )
        val afterUrlEdit = repo.settingsFlow.first()
        val hookA = afterUrlEdit.webhooks.first { it.id == idA }
        val hookB = afterUrlEdit.webhooks.first { it.id == idB }
        assertEquals("https://a.example.com/v2", hookA.url)
        assertNull(hookA.lastFinalizedDate)
        assertEquals("2026-11-29", hookB.lastFinalizedDate)
    }

    @Test
    fun `setWebhookEnabled, deleteWebhook, and resetAllWatermarks update metadata and purge secrets cleanly`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_crud.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        val idA = repo.upsertWebhook(name = "Hook A", url = "https://alpha.example.com/hook")
        val idB = repo.upsertWebhook(name = "Hook B", url = "https://beta.example.com/hook")

        repo.recordWebhookDelivery(
            webhookId = idA,
            entry = sampleLog(id = "log-1", webhookId = idA, webhookName = "Hook A"),
            newLastFinalizedDate = "2026-11-28",
            syncedAtMs = 5_000L
        )
        repo.recordWebhookDelivery(
            webhookId = idB,
            entry = sampleLog(id = "log-2", webhookId = idB, webhookName = "Hook B"),
            newLastFinalizedDate = "2026-11-29",
            syncedAtMs = 6_000L
        )

        repo.setWebhookEnabled(idA, enabled = false)
        var settings = repo.settingsFlow.first()
        assertFalse(settings.webhooks.first { it.id == idA }.enabled)
        assertTrue(settings.webhooks.first { it.id == idB }.enabled)

        repo.resetAllWatermarks()
        settings = repo.settingsFlow.first()
        assertNull(settings.webhooks.first { it.id == idA }.lastFinalizedDate)
        assertNull(settings.webhooks.first { it.id == idB }.lastFinalizedDate)
        assertEquals(5_000L, settings.webhooks.first { it.id == idA }.lastSyncedAtMs)

        repo.deleteWebhook(idA)
        settings = repo.settingsFlow.first()
        assertEquals(listOf(idB), settings.webhooks.map { it.id })

        // Deleting the last webhook clears both metadata and encrypted credentials completely
        repo.deleteWebhook(idB)
        settings = repo.settingsFlow.first()
        assertTrue(settings.webhooks.isEmpty())
    }

    @Test
    fun `recordWebhookDelivery enforces monotonic per-webhook watermarks and 100-entry log ring buffer`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_ring_buffer.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        val idA = repo.upsertWebhook(name = "Hook A", url = "https://a.example.com/hook")

        for (i in 1..115) {
            repo.recordWebhookDelivery(
                webhookId = idA,
                entry = DeliveryLogEntry(
                    id = "entry-$i",
                    timestampMs = i * 1_000L,
                    webhookId = idA,
                    webhookName = "Hook A",
                    targetDates = listOf("2026-11-29"),
                    trigger = SyncTrigger.AUTO,
                    outcome = DeliveryOutcome.SUCCESS,
                    httpCode = 200,
                    daysSent = 1,
                    message = "Delivered #$i"
                ),
                newLastFinalizedDate = if (i <= 100) "2026-11-25" else "2026-11-20",
                syncedAtMs = i * 1_000L
            )
        }

        // Null webhookId log entry (e.g. UserLocked across all webhooks) keeps watermark intact
        repo.recordWebhookDelivery(
            webhookId = null,
            entry = DeliveryLogEntry(
                id = "entry-locked",
                timestampMs = 200_000L,
                webhookId = null,
                webhookName = "All Webhooks",
                trigger = SyncTrigger.AUTO,
                outcome = DeliveryOutcome.USER_LOCKED,
                message = "Device is locked"
            ),
            newLastFinalizedDate = "2026-11-30"
        )

        val state = repo.settingsFlow.first()
        assertEquals(SettingsRepository.MAX_LOG_ENTRIES, state.deliveryLogs.size)
        assertEquals(100, SettingsRepository.MAX_LOG_ENTRIES)
        assertEquals("entry-locked", state.deliveryLogs.first().id)
        assertEquals("entry-17", state.deliveryLogs.last().id)

        val hookA = state.webhooks.first { it.id == idA }
        // Older date ("2026-11-20") must not regress watermark ("2026-11-25")
        assertEquals("2026-11-25", hookA.lastFinalizedDate)
        assertEquals(115_000L, hookA.lastSyncedAtMs)
    }

    @Test
    fun `GeneralSecurityException and AEADBadTagException clear unreadable credentials and recover cleanly`() = runTest {
        val exceptions = listOf(
            GeneralSecurityException("Simulated Keystore key invalidation"),
            AEADBadTagException("Simulated GCM tag mismatch")
        )

        for ((idx, exception) in exceptions.withIndex()) {
            val file = File(tempFolder.newFolder(), "settings_corrupt_$idx.preferences_pb")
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
            repo.setWifiOnly(true)
            repo.upsertWebhook(
                name = "Saved Hook",
                url = "https://hooks.example.com/usage",
                headers = listOf(CustomHeader("Authorization", "Bearer old-token"))
            )

            cipher.decryptFailure = exception

            val corrupted = repo.settingsFlow.first()
            assertTrue(corrupted.credentialsCorrupted)
            assertTrue(corrupted.webhooks.isEmpty())
            assertEquals("My Phone", corrupted.deviceLabel)
            assertEquals(SyncInterval.SIX_HOURS, corrupted.syncInterval)
            assertTrue(corrupted.wifiOnly)

            cipher.decryptFailure = null
            assertTrue(repo.settingsFlow.first().credentialsCorrupted)

            if (idx == 0) {
                val newId = repo.upsertWebhook(name = "Recovered Hook", url = "https://hooks.example.com/new")
                val recovered = repo.settingsFlow.first()
                assertFalse(recovered.credentialsCorrupted)
                assertEquals(1, recovered.webhooks.size)
                assertEquals(newId, recovered.webhooks.first().id)
                assertEquals("https://hooks.example.com/new", recovered.webhooks.first().url)
            } else {
                repo.resetCorruptedCredentials()
                val reset = repo.settingsFlow.first()
                assertFalse(reset.credentialsCorrupted)
                assertTrue(reset.webhooks.isEmpty())
            }
        }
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

    private fun sampleLog(
        id: String,
        webhookId: String,
        webhookName: String
    ) = DeliveryLogEntry(
        id = id,
        timestampMs = 1_000L,
        webhookId = webhookId,
        webhookName = webhookName,
        targetDates = listOf("2026-11-28"),
        trigger = SyncTrigger.MANUAL,
        outcome = DeliveryOutcome.SUCCESS,
        httpCode = 200
    )
}
