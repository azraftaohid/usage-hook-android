package me.azraftaohid.usagehook.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException

class SettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeCipher(var failDecrypt: Boolean = false) : CredentialCipher {
        override fun encrypt(plaintext: String): String = "ENC:$plaintext"
        override fun decrypt(ciphertext: String): String {
            if (failDecrypt) throw GeneralSecurityException("Keystore key invalidated")
            if (!ciphertext.startsWith("ENC:")) throw GeneralSecurityException("Bad ciphertext")
            return ciphertext.removePrefix("ENC:")
        }
        override fun resetKey() {
            failDecrypt = false
        }
    }

    @Test
    fun `changing webhook URL atomically resets lastFinalizedDate while preserving other settings`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_url_change.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = FakeCipher(),
            json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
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

        // Saving identical URL keeps watermark intact
        repo.saveWebhookUrl("https://first.example.com/hook")
        assertEquals("2026-11-28", repo.settingsFlow.first().lastFinalizedDate)

        // Saving a DIFFERENT URL resets lastFinalizedDate to null in the same transaction
        repo.saveWebhookUrl("https://second.example.com/hook")
        val updated = repo.settingsFlow.first()
        assertEquals("https://second.example.com/hook", updated.credentials.webhookUrl)
        assertNull(updated.lastFinalizedDate)
    }

    @Test
    fun `GeneralSecurityException clears only unreadable credentials key and emits credentialsCorrupted until resaved`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_corrupt.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val cipher = FakeCipher()
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = cipher,
            json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
            defaultDeviceLabel = "Pixel Test"
        )

        repo.setDeviceLabel("My Phone")
        repo.setSyncInterval(SyncInterval.SIX_HOURS)
        repo.saveWebhookUrl("https://hooks.example.com/usage")

        // Simulate Keystore invalidation
        cipher.failDecrypt = true

        val corruptedState = repo.settingsFlow.first()
        assertTrue(corruptedState.credentialsCorrupted)
        assertEquals("", corruptedState.credentials.webhookUrl)
        assertEquals("My Phone", corruptedState.deviceLabel)
        assertEquals(SyncInterval.SIX_HOURS, corruptedState.syncInterval)

        // Even after cipher recovers, credentialsCorrupted stays true until user saves new credentials
        cipher.failDecrypt = false
        assertTrue(repo.settingsFlow.first().credentialsCorrupted)

        // Saving new credentials clears the recovery banner flag
        repo.saveWebhookUrl("https://hooks.example.com/new")
        val recovered = repo.settingsFlow.first()
        assertFalse(recovered.credentialsCorrupted)
        assertEquals("https://hooks.example.com/new", recovered.credentials.webhookUrl)
    }
}
