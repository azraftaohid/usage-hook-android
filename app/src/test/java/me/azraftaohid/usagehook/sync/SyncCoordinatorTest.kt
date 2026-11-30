package me.azraftaohid.usagehook.sync

import androidx.work.ListenableWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.CustomHeader
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsRepository
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.WebhookEndpoint
import me.azraftaohid.usagehook.usage.AppUsageSummary
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.RawEventsExportResult
import me.azraftaohid.usagehook.usage.RetentionProbeResult
import me.azraftaohid.usagehook.usage.UsageDataSource
import me.azraftaohid.usagehook.usage.UsageReadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class SyncCoordinatorTest {

    private class FakeSettingsStore(initial: AppSettings) : SettingsStore {
        private val state = MutableStateFlow(initial)
        override val settingsFlow: Flow<AppSettings> = state.asStateFlow()

        override suspend fun ensureInitialized() = Unit

        override suspend fun getCurrentSettings(): AppSettings = state.value

        override suspend fun upsertWebhook(
            id: String?,
            name: String,
            url: String,
            headers: List<CustomHeader>,
            enabled: Boolean
        ): String {
            val webhookId = id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            val cleanUrl = url.trim()
            val list = state.value.webhooks.toMutableList()
            val index = list.indexOfFirst { it.id == webhookId }
            if (index >= 0) {
                val existing = list[index]
                val urlChanged = existing.url != cleanUrl
                list[index] = existing.copy(
                    name = name.trim(),
                    url = cleanUrl,
                    headers = headers,
                    enabled = enabled,
                    lastFinalizedDate = if (urlChanged) null else existing.lastFinalizedDate
                )
            } else {
                list.add(
                    WebhookEndpoint(
                        id = webhookId,
                        name = name.trim(),
                        url = cleanUrl,
                        headers = headers,
                        enabled = enabled
                    )
                )
            }
            state.value = state.value.copy(webhooks = list, credentialsCorrupted = false)
            return webhookId
        }

        override suspend fun setWebhookEnabled(webhookId: String, enabled: Boolean) {
            state.value = state.value.copy(
                webhooks = state.value.webhooks.map {
                    if (it.id == webhookId) it.copy(enabled = enabled) else it
                }
            )
        }

        override suspend fun deleteWebhook(webhookId: String) {
            state.value = state.value.copy(
                webhooks = state.value.webhooks.filterNot { it.id == webhookId }
            )
        }

        override suspend fun resetAllWatermarks() {
            state.value = state.value.copy(
                webhooks = state.value.webhooks.map { it.copy(lastFinalizedDate = null) }
            )
        }

        override suspend fun recordWebhookDelivery(
            webhookId: String?,
            entry: DeliveryLogEntry,
            newLastFinalizedDate: String?,
            syncedAtMs: Long?
        ) {
            val updatedLogs = (listOf(entry) + state.value.deliveryLogs).take(SettingsRepository.MAX_LOG_ENTRIES)
            val updatedWebhooks = if (webhookId != null && (newLastFinalizedDate != null || syncedAtMs != null)) {
                state.value.webhooks.map { webhook ->
                    if (webhook.id != webhookId) {
                        webhook
                    } else {
                        val currentWatermark = webhook.lastFinalizedDate
                        val nextWatermark = if (
                            newLastFinalizedDate != null &&
                            (currentWatermark == null || newLastFinalizedDate > currentWatermark)
                        ) {
                            newLastFinalizedDate
                        } else {
                            currentWatermark
                        }
                        webhook.copy(
                            lastFinalizedDate = nextWatermark,
                            lastSyncedAtMs = syncedAtMs ?: webhook.lastSyncedAtMs
                        )
                    }
                }
            } else {
                state.value.webhooks
            }
            state.value = state.value.copy(
                webhooks = updatedWebhooks,
                deliveryLogs = updatedLogs
            )
        }

        override suspend fun clearDeliveryLogs() {
            state.value = state.value.copy(deliveryLogs = emptyList())
        }

        override suspend fun resetCorruptedCredentials() {
            state.value = state.value.copy(webhooks = emptyList(), credentialsCorrupted = false)
        }

        override suspend fun setDeviceLabel(label: String) {
            state.value = state.value.copy(deviceLabel = label)
        }

        override suspend fun setAutoSyncEnabled(enabled: Boolean) {
            state.value = state.value.copy(autoSyncEnabled = enabled)
        }

        override suspend fun setSyncInterval(interval: SyncInterval) {
            state.value = state.value.copy(syncInterval = interval)
        }

        override suspend fun setWifiOnly(enabled: Boolean) {
            state.value = state.value.copy(wifiOnly = enabled)
        }

        fun snapshot(): AppSettings = state.value
    }

    private inner class FakeUsageDataSource(
        var probeResult: RetentionProbeResult = RetentionProbeResult.Success(null),
        var snapshotsByDate: Map<LocalDate, DailyUsageSnapshot> = emptyMap(),
        var forcedReadResult: UsageReadResult? = null
    ) : UsageDataSource {
        var probeCalls = 0
        var readCalls = 0
        val requestedDateBatches = mutableListOf<List<LocalDate>>()

        override fun probeEarliestRetainedDate(nowMs: Long, zoneId: ZoneId): RetentionProbeResult {
            probeCalls++
            return probeResult
        }

        override fun readSnapshotsForDates(
            dates: List<LocalDate>,
            zoneId: ZoneId,
            nowMs: Long
        ): UsageReadResult {
            readCalls++
            requestedDateBatches.add(dates)
            forcedReadResult?.let { return it }
            return UsageReadResult.Success(
                dates.map { date ->
                    snapshotsByDate[date] ?: emptySnapshot(date, isFinal = false)
                }
            )
        }

        override fun readTodayTotalMs(zoneId: ZoneId, nowMs: Long): Long? = 0L

        override fun readRawEventsForDebugExport(nowMs: Long): RawEventsExportResult =
            RawEventsExportResult.Error("unused")
    }

    private class FakeWebhookSender(
        private val handler: suspend (RecordedPost) -> WebhookDeliveryResult = {
            WebhookDeliveryResult.Success(httpCode = 200, durationMs = 25L)
        }
    ) : WebhookSender {
        data class RecordedPost(
            val url: String,
            val deliveryId: String,
            val customHeaders: List<CustomHeader>,
            val jsonBody: String,
            val allConfiguredUrls: Collection<String>
        )

        val posts = mutableListOf<RecordedPost>()

        override suspend fun postJson(
            url: String,
            deliveryId: String,
            customHeaders: List<CustomHeader>,
            jsonBody: String,
            allConfiguredUrls: Collection<String>
        ): WebhookDeliveryResult {
            val post = RecordedPost(url, deliveryId, customHeaders, jsonBody, allConfiguredUrls)
            posts.add(post)
            return handler(post)
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val zone = ZoneId.of("UTC")
    private val fixedNowMs = Instant.parse("2026-11-29T15:00:00Z").toEpochMilli()
    private val today = LocalDate.of(2026, 11, 29)

    private fun webhook(
        id: String = "wh-1",
        name: String = "Primary",
        url: String = "https://hooks.example.com/usage",
        enabled: Boolean = true,
        lastFinalizedDate: String? = null
    ) = WebhookEndpoint(
        id = id,
        name = name,
        url = url,
        headers = listOf(CustomHeader("X-API-Key", "secret")),
        enabled = enabled,
        lastFinalizedDate = lastFinalizedDate
    )

    private fun baseSettings(vararg endpoints: WebhookEndpoint) = AppSettings(
        webhooks = endpoints.toList(),
        deviceId = "dev-123",
        deviceLabel = "Pixel 9"
    )

    @Test
    fun `first run with null watermark syncs today only and advances lastFinalizedDate to yesterday on 200`() = runTest {
        val store = FakeSettingsStore(baseSettings(webhook(lastFinalizedDate = null)))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Success(today.minusDays(5)),
            snapshotsByDate = mapOf(
                today to sampleSnapshot(today, isFinal = false, foregroundMs = 12_000L)
            )
        )
        val sender = FakeWebhookSender()
        var seq = 0
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "sync-${++seq}" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        assertEquals(1, outcome.succeededCount)
        assertFalse(outcome.hasAnyFailure)
        assertFalse(outcome.shouldRetry)
        assertEquals(0, usageSource.probeCalls)
        assertEquals(listOf(listOf(today)), usageSource.requestedDateBatches)
        assertEquals(1, sender.posts.size)

        val payloadObj = json.parseToJsonElement(sender.posts[0].jsonBody).jsonObject
        val days = payloadObj["days"]?.jsonArray!!
        assertEquals(1, days.size)
        assertEquals(today.toString(), days[0].jsonObject["date"]?.jsonPrimitive?.content)
        assertEquals("false", days[0].jsonObject["isFinal"]?.jsonPrimitive?.content)

        val updated = store.snapshot()
        val wh = updated.webhooks.single()
        assertEquals(today.minusDays(1).toString(), wh.lastFinalizedDate)
        assertEquals(fixedNowMs, wh.lastSyncedAtMs)
        assertEquals(1, updated.deliveryLogs.size)
        assertEquals(DeliveryOutcome.SUCCESS, updated.deliveryLogs.single().outcome)
    }

    @Test
    fun `compute-once guarantee queries union dates once for multiple enabled webhooks and skips disabled ones`() = runTest {
        val dMinus3 = today.minusDays(3) // 11-26
        val dMinus2 = today.minusDays(2) // 11-27 (zero data -> skipped)
        val dMinus1 = today.minusDays(1) // 11-28

        val hookA = webhook(
            id = "wh-a",
            name = "Hook A",
            url = "https://a.example.com/hook",
            enabled = true,
            lastFinalizedDate = today.minusDays(4).toString() // needs 11-26, 11-27, 11-28, 11-29
        )
        val hookB = webhook(
            id = "wh-b",
            name = "Hook B",
            url = "http://192.168.1.50:8080/hook",
            enabled = true,
            lastFinalizedDate = dMinus2.toString() // needs 11-28, 11-29
        )
        val hookDisabled = webhook(
            id = "wh-c",
            name = "Hook Disabled",
            url = "https://disabled.example.com/hook",
            enabled = false,
            lastFinalizedDate = today.minusDays(6).toString()
        )

        val store = FakeSettingsStore(baseSettings(hookA, hookB, hookDisabled))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Success(dMinus3),
            snapshotsByDate = mapOf(
                dMinus3 to sampleSnapshot(dMinus3, isFinal = true, foregroundMs = 20_000L),
                dMinus2 to emptySnapshot(dMinus2, isFinal = true), // zero-overwrite protection skips
                dMinus1 to sampleSnapshot(dMinus1, isFinal = true, foregroundMs = 45_000L),
                today to sampleSnapshot(today, isFinal = false, foregroundMs = 10_000L)
            )
        )
        val sender = FakeWebhookSender()
        var seq = 0
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "sync-${++seq}" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSyncAll(SyncTrigger.AUTO, zone)
        assertEquals(2, outcome.succeededCount)
        assertFalse(outcome.hasAnyFailure)
        assertFalse(outcome.shouldRetry)

        // Compute-once invariant: exactly 1 retention probe and 1 snapshots query covering ONLY enabled union
        assertEquals(1, usageSource.probeCalls)
        assertEquals(1, usageSource.readCalls)
        assertEquals(listOf(listOf(dMinus3, dMinus2, dMinus1, today)), usageSource.requestedDateBatches)

        // Only enabled hooks receive POSTs; disabled hook is skipped
        assertEquals(2, sender.posts.size)
        val postA = sender.posts.first { it.url == hookA.url }
        val postB = sender.posts.first { it.url == hookB.url }
        assertNotEquals(postA.deliveryId, postB.deliveryId)

        // All configured URLs (including disabled) are passed for error scrubbing
        assertEquals(
            setOf(hookA.url, hookB.url, hookDisabled.url),
            postA.allConfiguredUrls.toSet()
        )

        val sentDatesA = json.parseToJsonElement(postA.jsonBody)
            .jsonObject["days"]?.jsonArray!!.map { it.jsonObject["date"]?.jsonPrimitive?.content }
        val sentDatesB = json.parseToJsonElement(postB.jsonBody)
            .jsonObject["days"]?.jsonArray!!.map { it.jsonObject["date"]?.jsonPrimitive?.content }

        assertEquals(listOf(dMinus3.toString(), dMinus1.toString(), today.toString()), sentDatesA)
        assertEquals(listOf(dMinus1.toString(), today.toString()), sentDatesB)

        val updated = store.snapshot()
        assertEquals(dMinus1.toString(), updated.webhooks.first { it.id == "wh-a" }.lastFinalizedDate)
        assertEquals(dMinus1.toString(), updated.webhooks.first { it.id == "wh-b" }.lastFinalizedDate)
        assertEquals(hookDisabled.lastFinalizedDate, updated.webhooks.first { it.id == "wh-c" }.lastFinalizedDate)
    }

    @Test
    fun `fault isolation allows Webhook B to succeed and advance watermark when Webhook A gets 401 or 500`() = runTest {
        val initialWmA = today.minusDays(3).toString()
        val initialWmB = today.minusDays(2).toString()

        val failureCases = listOf(
            Triple(
                WebhookDeliveryResult.PermanentFailure(httpCode = 401, durationMs = 15L, summary = "Unauthorized"),
                DeliveryOutcome.PERMANENT_FAILURE,
                false
            ),
            Triple(
                WebhookDeliveryResult.RetryableFailure(httpCode = 500, durationMs = 15L, summary = "Server 500"),
                DeliveryOutcome.RETRYABLE_FAILURE,
                true
            )
        )

        for ((failureResponse, expectedOutcomeA, expectedRetry) in failureCases) {
            val hookA = webhook(id = "wh-a", name = "Failing Hook", url = "https://a.example.com/hook", lastFinalizedDate = initialWmA)
            val hookB = webhook(id = "wh-b", name = "Healthy Hook", url = "https://b.example.com/hook", lastFinalizedDate = initialWmB)

            val store = FakeSettingsStore(baseSettings(hookA, hookB))
            val usageSource = FakeUsageDataSource(
                probeResult = RetentionProbeResult.Success(today.minusDays(2)),
                snapshotsByDate = mapOf(
                    today.minusDays(2) to sampleSnapshot(today.minusDays(2), isFinal = true, foregroundMs = 5_000L),
                    today.minusDays(1) to sampleSnapshot(today.minusDays(1), isFinal = true, foregroundMs = 8_000L),
                    today to sampleSnapshot(today, isFinal = false, foregroundMs = 2_000L)
                )
            )
            val sender = FakeWebhookSender { post ->
                if (post.url == hookA.url) {
                    failureResponse
                } else {
                    WebhookDeliveryResult.Success(httpCode = 200, durationMs = 20L)
                }
            }
            var seq = 0
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs },
                idGenerator = { "sync-${++seq}" },
                androidSdk = 36,
                appVersion = "1.0.0"
            )

            val outcome = coordinator.runSyncAll(SyncTrigger.AUTO, zone)
            assertEquals(1, outcome.succeededCount)
            assertEquals(1, outcome.failedCount)
            assertTrue(outcome.hasAnyFailure)
            assertEquals(expectedRetry, outcome.shouldRetry)

            val updated = store.snapshot()
            val updatedA = updated.webhooks.first { it.id == "wh-a" }
            val updatedB = updated.webhooks.first { it.id == "wh-b" }

            // Webhook A did NOT advance watermark; Webhook B DID advance watermark
            assertEquals(initialWmA, updatedA.lastFinalizedDate)
            assertNull(updatedA.lastSyncedAtMs)
            assertEquals(today.minusDays(1).toString(), updatedB.lastFinalizedDate)
            assertEquals(fixedNowMs, updatedB.lastSyncedAtMs)

            assertEquals(expectedOutcomeA, updated.deliveryLogs.first { it.webhookId == "wh-a" }.outcome)
            assertEquals(DeliveryOutcome.SUCCESS, updated.deliveryLogs.first { it.webhookId == "wh-b" }.outcome)

            val workerResult = UsageSyncWorker.mapOutcomeToWorkResult(outcome, runAttemptCount = 0)
            assertEquals(
                if (expectedRetry) ListenableWorker.Result.retry() else ListenableWorker.Result.success(),
                workerResult
            )
        }
    }

    @Test
    fun `UserLocked on probe or read logs USER_LOCKED, sends 0 POSTs, preserves watermarks, and sets shouldRetry`() = runTest {
        val initialWatermark = today.minusDays(3).toString()

        for (lockedOnProbe in listOf(true, false)) {
            val hookA = webhook(id = "wh-a", name = "Hook A", lastFinalizedDate = initialWatermark)
            val store = FakeSettingsStore(baseSettings(hookA))
            val usageSource = FakeUsageDataSource(
                probeResult = if (lockedOnProbe) {
                    RetentionProbeResult.UserLocked
                } else {
                    RetentionProbeResult.Success(today.minusDays(1))
                },
                forcedReadResult = if (lockedOnProbe) null else UsageReadResult.UserLocked
            )
            val sender = FakeWebhookSender()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs },
                idGenerator = { "sync-locked" },
                androidSdk = 36,
                appVersion = "1.0.0"
            )

            val outcome = coordinator.runSyncAll(SyncTrigger.AUTO, zone)
            assertTrue(outcome.shouldRetry)
            assertEquals(0, sender.posts.size)
            assertEquals(initialWatermark, store.snapshot().webhooks.single().lastFinalizedDate)
            assertEquals(DeliveryOutcome.USER_LOCKED, store.snapshot().deliveryLogs.single().outcome)
            assertEquals(
                ListenableWorker.Result.retry(),
                UsageSyncWorker.mapOutcomeToWorkResult(outcome, runAttemptCount = 0)
            )
        }
    }

    @Test
    fun `per-webhook TEST ping does not read usage stats and never advances watermark`() = runTest {
        val initialWatermark = today.minusDays(3).toString()
        val hookA = webhook(id = "wh-a", name = "Hook A", lastFinalizedDate = initialWatermark)
        val store = FakeSettingsStore(baseSettings(hookA))
        val usageSource = FakeUsageDataSource()
        val sender = FakeWebhookSender()
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "test-uuid-1" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val testOutcome = coordinator.runTestWebhook("wh-a", zone)
        assertEquals(1, testOutcome.succeededCount)
        assertFalse(testOutcome.shouldRetry)
        assertEquals(0, usageSource.probeCalls)
        assertEquals(0, usageSource.readCalls)
        assertEquals(1, sender.posts.size)
        assertEquals(initialWatermark, store.snapshot().webhooks.single().lastFinalizedDate)
        assertNull(store.snapshot().webhooks.single().lastSyncedAtMs)
        assertEquals(SyncTrigger.TEST, store.snapshot().deliveryLogs.single().trigger)
    }

    @Test
    fun `per-webhook BACKFILL sends retained days with observed data plus today and isolates other webhooks`() = runTest {
        val dMinus3 = today.minusDays(3)
        val dMinus2 = today.minusDays(2)
        val dMinus1 = today.minusDays(1)

        val hookA = webhook(id = "wh-a", name = "Hook A", url = "https://a.example.com/hook", lastFinalizedDate = dMinus1.toString())
        val hookB = webhook(id = "wh-b", name = "Hook B", url = "https://b.example.com/hook", lastFinalizedDate = dMinus3.toString())

        val store = FakeSettingsStore(baseSettings(hookA, hookB))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Success(dMinus3),
            snapshotsByDate = mapOf(
                dMinus3 to sampleSnapshot(dMinus3, isFinal = true, foregroundMs = 15_000L),
                dMinus2 to emptySnapshot(dMinus2, isFinal = true), // zero-overwrite protection skips this
                dMinus1 to sampleSnapshot(dMinus1, isFinal = true, foregroundMs = 25_000L),
                today to sampleSnapshot(today, isFinal = false, foregroundMs = 5_000L)
            )
        )
        val sender = FakeWebhookSender()
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "sync-backfill" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSyncWebhook("wh-a", SyncTrigger.BACKFILL, zone)
        assertEquals(1, outcome.succeededCount)
        assertEquals(1, usageSource.probeCalls)
        assertEquals(listOf(listOf(dMinus3, dMinus2, dMinus1, today)), usageSource.requestedDateBatches)
        assertEquals(1, sender.posts.size)
        assertEquals(hookA.url, sender.posts.single().url)

        val sentDates = json.parseToJsonElement(sender.posts[0].jsonBody)
            .jsonObject["days"]?.jsonArray!!.map { it.jsonObject["date"]?.jsonPrimitive?.content }
        assertEquals(listOf(dMinus3.toString(), dMinus1.toString(), today.toString()), sentDates)
        assertEquals(dMinus3.toString(), store.snapshot().webhooks.first { it.id == "wh-b" }.lastFinalizedDate)
    }

    @Test
    fun `per-webhook MANUAL sync delivers even to a disabled webhook without touching other webhooks`() = runTest {
        val hookA = webhook(id = "wh-a", name = "Disabled Hook", url = "https://a.example.com/hook", enabled = false)
        val hookB = webhook(id = "wh-b", name = "Other Hook", url = "https://b.example.com/hook", enabled = true)
        val store = FakeSettingsStore(baseSettings(hookA, hookB))
        val usageSource = FakeUsageDataSource(
            snapshotsByDate = mapOf(today to sampleSnapshot(today, isFinal = false, foregroundMs = 5_000L))
        )
        val sender = FakeWebhookSender()
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "sync-manual-single" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSyncWebhook("wh-a", SyncTrigger.MANUAL, zone)
        assertEquals(1, outcome.succeededCount)
        assertEquals(1, sender.posts.size)
        assertEquals(hookA.url, sender.posts.single().url)
        assertEquals(today.minusDays(1).toString(), store.snapshot().webhooks.first { it.id == "wh-a" }.lastFinalizedDate)
        assertNull(store.snapshot().webhooks.first { it.id == "wh-b" }.lastFinalizedDate)
    }

    @Test
    fun `each sync and test attempt generates a distinct syncId`() = runTest {
        val store = FakeSettingsStore(baseSettings(webhook()))
        val usageSource = FakeUsageDataSource(
            snapshotsByDate = mapOf(today to sampleSnapshot(today, isFinal = false, foregroundMs = 5_000L))
        )
        val sender = FakeWebhookSender()
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        coordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        coordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        coordinator.runTestWebhook("wh-1", zone)

        assertEquals(3, sender.posts.size)
        val deliveryIds = sender.posts.map { it.deliveryId }
        val payloadIds = sender.posts.map {
            json.parseToJsonElement(it.jsonBody).jsonObject["syncId"]?.jsonPrimitive?.content
        }
        assertEquals(3, deliveryIds.toSet().size)
        assertEquals(deliveryIds, payloadIds)
        assertNotEquals(deliveryIds[0], deliveryIds[1])
    }

    @Test
    fun `concurrent sync calls serialize strictly via process-wide Mutex`() = runBlocking {
        val store = FakeSettingsStore(baseSettings(webhook()))
        val usageSource = FakeUsageDataSource(
            snapshotsByDate = mapOf(today to sampleSnapshot(today, isFinal = false, foregroundMs = 5_000L))
        )
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val activeCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val callIndex = AtomicInteger(0)

        val sender = FakeWebhookSender {
            val active = activeCount.incrementAndGet()
            maxConcurrent.accumulateAndGet(active, ::maxOf)
            try {
                if (callIndex.getAndIncrement() == 0) {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                }
                WebhookDeliveryResult.Success(httpCode = 200, durationMs = 10L)
            } finally {
                activeCount.decrementAndGet()
            }
        }

        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val job1 = async(Dispatchers.Default) { coordinator.runSyncAll(SyncTrigger.MANUAL, zone) }
        firstStarted.await()

        val job2 = async(Dispatchers.Default) { coordinator.runSyncAll(SyncTrigger.AUTO, zone) }
        releaseFirst.complete(Unit)

        val results = awaitAll(job1, job2)
        assertTrue(results.all { it.succeededCount == 1 && !it.hasAnyFailure })
        assertEquals(1, maxConcurrent.get())
        assertEquals(2, sender.posts.size)
    }

    @Test
    fun `UsageSyncWorker maps MultiSyncOutcome and runAttemptCount to expected WorkManager Results`() {
        val successOutcome = MultiSyncOutcome(
            trigger = SyncTrigger.AUTO,
            shouldRetry = false
        )
        assertEquals(
            ListenableWorker.Result.success(),
            UsageSyncWorker.mapOutcomeToWorkResult(successOutcome, runAttemptCount = 0)
        )

        val retryOutcome = MultiSyncOutcome(
            trigger = SyncTrigger.AUTO,
            shouldRetry = true
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            UsageSyncWorker.mapOutcomeToWorkResult(retryOutcome, runAttemptCount = 0)
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            UsageSyncWorker.mapOutcomeToWorkResult(retryOutcome, runAttemptCount = 2)
        )
        assertEquals(
            ListenableWorker.Result.success(),
            UsageSyncWorker.mapOutcomeToWorkResult(retryOutcome, runAttemptCount = 3)
        )

        val permanentFailureOutcome = MultiSyncOutcome(
            trigger = SyncTrigger.AUTO,
            results = listOf(
                WebhookSyncResult(
                    webhookId = "wh-1",
                    webhookName = "Hook",
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    entry = DeliveryLogEntry(
                        id = "id-1",
                        timestampMs = 1_000L,
                        webhookId = "wh-1",
                        webhookName = "Hook",
                        trigger = SyncTrigger.AUTO,
                        outcome = DeliveryOutcome.PERMANENT_FAILURE
                    ),
                    shouldRetry = false
                )
            ),
            shouldRetry = false
        )
        assertEquals(
            ListenableWorker.Result.success(),
            UsageSyncWorker.mapOutcomeToWorkResult(permanentFailureOutcome, runAttemptCount = 0)
        )
    }

    private fun emptySnapshot(date: LocalDate, isFinal: Boolean): DailyUsageSnapshot {
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return DailyUsageSnapshot(
            date = date.toString(),
            timezone = zone.id,
            windowStartMs = start,
            windowEndMs = end,
            isFinal = isFinal,
            totalScreenOnMs = 0L,
            totalAppForegroundMs = 0L,
            screenOnCount = 0,
            unlockCount = 0,
            hadObservedData = false,
            apps = emptyList()
        )
    }

    private fun sampleSnapshot(date: LocalDate, isFinal: Boolean, foregroundMs: Long): DailyUsageSnapshot {
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = minOf(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), fixedNowMs)
        return DailyUsageSnapshot(
            date = date.toString(),
            timezone = zone.id,
            windowStartMs = start,
            windowEndMs = end,
            isFinal = isFinal,
            totalScreenOnMs = foregroundMs + 2_000L,
            totalAppForegroundMs = foregroundMs,
            screenOnCount = 1,
            unlockCount = 1,
            hadObservedData = true,
            apps = listOf(
                AppUsageSummary(
                    packageName = "com.app.sample",
                    appName = "Sample",
                    foregroundMs = foregroundMs,
                    launchCount = 1,
                    lastUsedMs = end,
                    isLaunchable = true
                )
            )
        )
    }
}
