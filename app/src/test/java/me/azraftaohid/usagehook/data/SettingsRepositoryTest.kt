package me.azraftaohid.usagehook.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
            repo.setSyncIntervalMinutes(360L)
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
            assertEquals(360L, corrupted.scheduleConfig.intervalMinutes)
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

    @Test
    fun `retainSentPayloads defaults to true and turning it off keeps existing payloads while stopping new saves`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_payload_toggle.preferences_pb")
        val payloadDir = tempFolder.newFolder()
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val payloadStore = FilePayloadStore(payloadDir)
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test",
            payloadStore = payloadStore
        )

        // Default is ON when key is absent
        assertTrue(repo.settingsFlow.first().retainSentPayloads)

        val idA = repo.upsertWebhook(name = "Hook A", url = "https://a.example.com/hook")
        val firstJson = """{"syncId":"log-1","days":[{"date":"2026-11-29"}]}"""
        repo.recordWebhookDelivery(
            webhookId = idA,
            entry = sampleLog(id = "log-1", webhookId = idA, webhookName = "Hook A"),
            sentPayloadJson = firstJson
        )

        val afterFirst = repo.settingsFlow.first()
        val firstEntry = afterFirst.deliveryLogs.single()
        assertTrue(firstEntry.hasPayload)
        assertEquals(firstJson.toByteArray(StandardCharsets.UTF_8).size, firstEntry.payloadBytes)
        assertEquals(firstJson, repo.readDeliveryPayload("log-1"))

        // Turn OFF retainSentPayloads: existing payload MUST remain intact
        repo.setRetainSentPayloads(false)
        assertFalse(repo.settingsFlow.first().retainSentPayloads)
        assertEquals(firstJson, repo.readDeliveryPayload("log-1"))

        // Recording a new delivery while OFF does NOT save a new payload
        val secondJson = """{"syncId":"log-2","days":[{"date":"2026-11-30"}]}"""
        repo.recordWebhookDelivery(
            webhookId = idA,
            entry = sampleLog(id = "log-2", webhookId = idA, webhookName = "Hook A"),
            sentPayloadJson = secondJson
        )

        val afterSecond = repo.settingsFlow.first()
        val secondEntry = afterSecond.deliveryLogs.first { it.id == "log-2" }
        val preservedFirst = afterSecond.deliveryLogs.first { it.id == "log-1" }
        assertFalse(secondEntry.hasPayload)
        assertNull(secondEntry.payloadBytes)
        assertNull(repo.readDeliveryPayload("log-2"))

        assertTrue(preservedFirst.hasPayload)
        assertEquals(firstJson, repo.readDeliveryPayload("log-1"))
    }

    @Test
    fun `payloads evicted past MAX_LOG_ENTRIES are pruned and clearDeliveryLogs removes all stored payloads`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_payload_prune.preferences_pb")
        val payloadDir = tempFolder.newFolder()
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val payloadStore = FilePayloadStore(payloadDir)
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test",
            payloadStore = payloadStore
        )

        val idA = repo.upsertWebhook(name = "Hook A", url = "https://a.example.com/hook")

        for (i in 1..105) {
            repo.recordWebhookDelivery(
                webhookId = idA,
                entry = sampleLog(id = "entry-$i", webhookId = idA, webhookName = "Hook A"),
                sentPayloadJson = """{"syncId":"entry-$i"}"""
            )
        }

        val state = repo.settingsFlow.first()
        assertEquals(SettingsRepository.MAX_LOG_ENTRIES, state.deliveryLogs.size)

        // Entries 1..5 were evicted from the 100-entry ring buffer and their payloads must be pruned
        for (i in 1..5) {
            assertNull("Expected entry-$i payload to be pruned", repo.readDeliveryPayload("entry-$i"))
            assertFalse(File(payloadDir, "entry-$i.json.gz").exists())
        }
        // Retained entries 6..105 remain readable
        assertEquals("""{"syncId":"entry-6"}""", repo.readDeliveryPayload("entry-6"))
        assertEquals("""{"syncId":"entry-105"}""", repo.readDeliveryPayload("entry-105"))
        assertEquals(SettingsRepository.MAX_LOG_ENTRIES, payloadDir.listFiles()?.size)

        // clearDeliveryLogs clears both DataStore entries and payload files
        repo.clearDeliveryLogs()
        assertTrue(repo.settingsFlow.first().deliveryLogs.isEmpty())
        assertNull(repo.readDeliveryPayload("entry-105"))
        assertTrue(payloadDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `decodes legacy delivery logs lacking hasPayload and payloadBytes fields`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_legacy_logs.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val legacyJson = """
            [
              {
                "id": "legacy-1",
                "timestampMs": 1700000000000,
                "webhookId": "wh-1",
                "webhookName": "Legacy Hook",
                "targetDates": ["2026-11-28"],
                "trigger": "AUTO",
                "outcome": "SUCCESS",
                "httpCode": 200,
                "durationMs": 42,
                "daysSent": 1,
                "message": "Delivered 1 day(s) (HTTP 200)."
              }
            ]
        """.trimIndent()

        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("delivery_logs")] = legacyJson
        }

        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        val settings = repo.settingsFlow.first()
        assertTrue(settings.retainSentPayloads)
        assertEquals(1, settings.deliveryLogs.size)
        val entry = settings.deliveryLogs.single()
        assertEquals("legacy-1", entry.id)
        assertEquals(DeliveryOutcome.SUCCESS, entry.outcome)
        assertFalse(entry.hasPayload)
        assertNull(entry.payloadBytes)
    }

    @Test
    fun `concurrent recordWebhookDelivery and clearDeliveryLogs keep DataStore flags and disk files consistent`() = runBlocking {
        val file = File(tempFolder.newFolder(), "settings_concurrent_logs.preferences_pb")
        val payloadDir = tempFolder.newFolder()
        val dataStore = PreferenceDataStoreFactory.create { file }
        val payloadStore = FilePayloadStore(payloadDir)
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test",
            payloadStore = payloadStore
        )

        val webhookId = repo.upsertWebhook(name = "Hook A", url = "https://a.example.com/hook")

        val jobs = (1..40).map { i ->
            async(Dispatchers.Default) {
                if (i % 7 == 0) {
                    repo.clearDeliveryLogs()
                } else {
                    repo.recordWebhookDelivery(
                        webhookId = webhookId,
                        entry = sampleLog(id = "conc-$i", webhookId = webhookId, webhookName = "Hook A"),
                        sentPayloadJson = """{"syncId":"conc-$i","seq":$i}"""
                    )
                }
            }
        }
        jobs.awaitAll()

        val finalState = repo.settingsFlow.first()
        val storedIdsInPrefs = finalState.deliveryLogs.map { it.id }.toSet()
        for (entry in finalState.deliveryLogs) {
            assertTrue("Expected hasPayload=true for ${entry.id}", entry.hasPayload)
            assertEquals(
                """{"syncId":"${entry.id}","seq":${entry.id.removePrefix("conc-")}}""",
                repo.readDeliveryPayload(entry.id)
            )
        }
        val filesOnDisk = payloadDir.listFiles().orEmpty()
            .filter { it.name.endsWith(FilePayloadStore.FILE_SUFFIX) }
            .map { it.name.removeSuffix(FilePayloadStore.FILE_SUFFIX) }
            .toSet()
        assertEquals(storedIdsInPrefs, filesOnDisk)
    }

    @Test
    fun `migrates legacy sync_interval_hours lazily when sync_interval_minutes is absent`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_legacy_interval.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }

        dataStore.edit { prefs ->
            prefs[longPreferencesKey("sync_interval_hours")] = 6L
        }

        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        val migrated = repo.settingsFlow.first()
        assertEquals(SyncScheduleMode.INTERVAL, migrated.scheduleConfig.mode)
        assertEquals(360L, migrated.scheduleConfig.intervalMinutes)
        assertTrue(migrated.scheduleConfig.scheduledTimes.isEmpty())

        // Once sync_interval_minutes is explicitly written, it takes precedence over legacy hours
        repo.setSyncIntervalMinutes(40L)
        assertEquals(40L, repo.settingsFlow.first().scheduleConfig.intervalMinutes)
    }

    @Test
    fun `persists schedule mode, custom intervalMinutes, and sorted scheduledTimes independently across mode switches`() = runTest {
        val file = File(tempFolder.newFolder(), "settings_flexible_schedule.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        // Default values
        val initial = repo.settingsFlow.first()
        assertEquals(SyncScheduleMode.INTERVAL, initial.scheduleConfig.mode)
        assertEquals(SyncScheduleConfig.DEFAULT_INTERVAL_MINUTES, initial.scheduleConfig.intervalMinutes)
        assertTrue(initial.scheduleConfig.scheduledTimes.isEmpty())

        // Custom interval values (40m, then 280m)
        repo.setSyncIntervalMinutes(40L)
        assertEquals(40L, repo.settingsFlow.first().scheduleConfig.intervalMinutes)
        repo.setSyncIntervalMinutes(280L)
        assertEquals(280L, repo.settingsFlow.first().scheduleConfig.intervalMinutes)

        // Unsorted + duplicate daily times are persisted normalized and sorted
        repo.setScheduledTimes(
            listOf(
                DailySyncTime(21, 30),
                DailySyncTime(8, 0),
                DailySyncTime(14, 15),
                DailySyncTime(8, 0)
            )
        )
        val expectedTimes = listOf(
            DailySyncTime(8, 0),
            DailySyncTime(14, 15),
            DailySyncTime(21, 30)
        )

        // Switching to DAILY_TIMES preserves intervalMinutes
        repo.setScheduleMode(SyncScheduleMode.DAILY_TIMES)
        val inDailyMode = repo.settingsFlow.first()
        assertEquals(SyncScheduleMode.DAILY_TIMES, inDailyMode.scheduleConfig.mode)
        assertEquals(280L, inDailyMode.scheduleConfig.intervalMinutes)
        assertEquals(expectedTimes, inDailyMode.scheduleConfig.scheduledTimes)

        // Switching back to INTERVAL preserves scheduledTimes
        repo.setScheduleMode(SyncScheduleMode.INTERVAL)
        val backInIntervalMode = repo.settingsFlow.first()
        assertEquals(SyncScheduleMode.INTERVAL, backInIntervalMode.scheduleConfig.mode)
        assertEquals(280L, backInIntervalMode.scheduleConfig.intervalMinutes)
        assertEquals(expectedTimes, backInIntervalMode.scheduleConfig.scheduledTimes)

        // Malformed persisted mode and scheduled times fall back safely without throwing
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("sync_schedule_mode")] = "INVALID_MODE"
            prefs[stringPreferencesKey("sync_scheduled_times")] = """[{"hour":99,"minute":0}]"""
        }
        val recovered = repo.settingsFlow.first()
        assertEquals(SyncScheduleMode.INTERVAL, recovered.scheduleConfig.mode)
        assertTrue(recovered.scheduleConfig.scheduledTimes.isEmpty())
        assertEquals(280L, recovered.scheduleConfig.intervalMinutes)
    }

    @Test
    fun `concurrent upsertDailySyncTime and removeDailySyncTime do not lose updates`() = runBlocking {
        val file = File(tempFolder.newFolder(), "settings_concurrent_daily_times.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create { file }
        val repo = SettingsRepository(
            dataStore = dataStore,
            cipher = AesGcmFakeCipher(),
            json = json,
            defaultDeviceLabel = "Pixel Test"
        )

        // Seed 4 slots that will be concurrently removed while 6 new slots are concurrently upserted
        val toRemove = listOf(
            DailySyncTime(1, 0),
            DailySyncTime(3, 0),
            DailySyncTime(5, 0),
            DailySyncTime(7, 0)
        )
        val toKeep = listOf(
            DailySyncTime(9, 0),
            DailySyncTime(11, 0)
        )
        val toAdd = listOf(
            DailySyncTime(13, 0),
            DailySyncTime(15, 0),
            DailySyncTime(17, 0),
            DailySyncTime(19, 0),
            DailySyncTime(21, 0),
            DailySyncTime(23, 0)
        )
        repo.setScheduledTimes(toRemove + toKeep)

        val removeJobs = toRemove.map { slot ->
            async(Dispatchers.Default) { repo.removeDailySyncTime(slot) }
        }
        val addJobs = toAdd.map { slot ->
            async(Dispatchers.Default) { repo.upsertDailySyncTime(slot) }
        }
        (removeJobs + addJobs).awaitAll()

        val finalTimes = repo.settingsFlow.first().scheduleConfig.scheduledTimes
        assertEquals((toKeep + toAdd).sorted(), finalTimes)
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
