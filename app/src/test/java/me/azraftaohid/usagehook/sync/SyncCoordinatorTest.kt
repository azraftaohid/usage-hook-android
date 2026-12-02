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
import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsRepository
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.WebhookEndpoint
import me.azraftaohid.usagehook.usage.AppUsageSummary
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.RawEventsExportResult
import me.azraftaohid.usagehook.usage.RetentionProbeResult
import me.azraftaohid.usagehook.usage.SnapshotDataSource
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
        val recordedPayloadsByEntryId = mutableMapOf<String, String?>()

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
            syncedAtMs: Long?,
            sentPayloadJson: String?
        ) {
            recordedPayloadsByEntryId[entry.id] = sentPayloadJson
            val entryWithPayloadMeta = if (sentPayloadJson != null && state.value.retainSentPayloads) {
                entry.copy(hasPayload = true, payloadBytes = sentPayloadJson.toByteArray().size)
            } else {
                entry
            }
            val updatedLogs = (listOf(entryWithPayloadMeta) + state.value.deliveryLogs)
                .take(SettingsRepository.MAX_LOG_ENTRIES)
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
            recordedPayloadsByEntryId.clear()
            state.value = state.value.copy(deliveryLogs = emptyList())
        }

        override suspend fun readDeliveryPayload(entryId: String): String? =
            recordedPayloadsByEntryId[entryId]

        override suspend fun resetCorruptedCredentials() {
            state.value = state.value.copy(webhooks = emptyList(), credentialsCorrupted = false)
        }

        override suspend fun setDeviceLabel(label: String) {
            state.value = state.value.copy(deviceLabel = label)
        }

        override suspend fun setAutoSyncEnabled(enabled: Boolean) {
            state.value = state.value.copy(autoSyncEnabled = enabled)
        }

        override suspend fun setScheduleMode(mode: SyncScheduleMode) {
            state.value = state.value.copy(
                scheduleConfig = state.value.scheduleConfig.copy(mode = mode)
            )
        }

        override suspend fun setSyncIntervalMinutes(minutes: Long) {
            state.value = state.value.copy(
                scheduleConfig = state.value.scheduleConfig.copy(intervalMinutes = minutes)
            )
        }

        override suspend fun setScheduledTimes(times: List<DailySyncTime>) {
            state.value = state.value.copy(
                scheduleConfig = state.value.scheduleConfig.copy(scheduledTimes = times)
            )
        }

        override suspend fun upsertDailySyncTime(candidate: DailySyncTime, editingTarget: DailySyncTime?) {
            val current = state.value.scheduleConfig.scheduledTimes
            val updated = (if (editingTarget != null) current.filterNot { it == editingTarget } else current) + candidate
            setScheduledTimes(updated.distinct().sorted())
        }

        override suspend fun removeDailySyncTime(target: DailySyncTime) {
            setScheduledTimes(state.value.scheduleConfig.scheduledTimes.filterNot { it == target })
        }

        override suspend fun setWifiOnly(enabled: Boolean) {
            state.value = state.value.copy(wifiOnly = enabled)
        }

        override suspend fun setRetainSentPayloads(enabled: Boolean) {
            state.value = state.value.copy(retainSentPayloads = enabled)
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
        val requestedEarliestEventDates = mutableListOf<LocalDate?>()

        override fun probeEarliestRetainedDate(nowMs: Long, zoneId: ZoneId): RetentionProbeResult {
            probeCalls++
            return probeResult
        }

        override fun readSnapshotsForDates(
            dates: List<LocalDate>,
            zoneId: ZoneId,
            nowMs: Long,
            earliestEventDate: LocalDate?
        ): UsageReadResult {
            readCalls++
            requestedDateBatches.add(dates)
            requestedEarliestEventDates.add(earliestEventDate)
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

    @Test
    fun `backfill spanning 22 past days plus today chunks into 4 chronological POSTs with distinct syncIds and progressive watermarks`() = runTest {
        val earliest = today.minusDays(22) // 2026-11-07 .. 2026-11-29 = 23 days -> 4 batches (7, 7, 7, 2)
        val allDates = (22L downTo 0L).map { today.minusDays(it) }
        val snapshots = allDates.associateWith { date ->
            val isToday = date == today
            val source = if (date.isBefore(today.minusDays(5))) {
                SnapshotDataSource.DAILY_STATS
            } else {
                SnapshotDataSource.EVENTS
            }
            sampleSnapshot(
                date = date,
                isFinal = !isToday,
                foregroundMs = 10_000L + (22 - date.until(today).days) * 1_000L,
                dataSource = source
            )
        }

        val store = FakeSettingsStore(baseSettings(webhook(id = "wh-1", lastFinalizedDate = null)))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Success(
                earliestRetainedDate = earliest,
                earliestEventDate = today.minusDays(5),
                earliestDailyStatsDate = earliest
            ),
            snapshotsByDate = snapshots
        )

        val observedWatermarksBeforeEachPost = mutableListOf<String?>()
        val observedActiveStates = mutableListOf<ActiveSyncState?>()
        lateinit var coordinator: SyncCoordinator
        val sender = FakeWebhookSender {
            observedWatermarksBeforeEachPost.add(store.snapshot().webhooks.single().lastFinalizedDate)
            observedActiveStates.add(coordinator.activeSyncState.value)
            WebhookDeliveryResult.Success(httpCode = 200, durationMs = 20L)
        }
        var seq = 0
        coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "batch-sync-${++seq}" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSyncWebhook("wh-1", SyncTrigger.BACKFILL, zone)

        assertEquals(1, outcome.succeededCount)
        assertFalse(outcome.hasAnyFailure)
        assertFalse(outcome.shouldRetry)
        assertEquals(23, outcome.totalDaysDelivered)
        assertEquals(4, outcome.totalBatchesCompleted)
        assertEquals(4, outcome.totalBatches)

        val result = outcome.results.single()
        assertEquals(DeliveryOutcome.SUCCESS, result.outcome)
        assertEquals(23, result.daysDelivered)
        assertEquals(23, result.totalDays)
        assertEquals(4, result.batchesCompleted)
        assertEquals(4, result.totalBatches)
        assertTrue(result.summary.contains("23"))
        assertTrue(result.summary.contains("4 batches"))

        // 4 POSTs with distinct syncIds/deliveryIds and chronological batch sizes [7, 7, 7, 2]
        assertEquals(4, sender.posts.size)
        assertEquals(listOf("batch-sync-1", "batch-sync-2", "batch-sync-3", "batch-sync-4"), sender.posts.map { it.deliveryId })
        val postedDateBatches = sender.posts.map { post ->
            val root = json.parseToJsonElement(post.jsonBody).jsonObject
            assertEquals(post.deliveryId, root["syncId"]?.jsonPrimitive?.content)
            root["days"]?.jsonArray!!.map { it.jsonObject["date"]?.jsonPrimitive?.content!! }
        }
        assertEquals(listOf(7, 7, 7, 2), postedDateBatches.map { it.size })
        assertEquals(allDates.map { it.toString() }, postedDateBatches.flatten())

        // Watermark progressed monotonically after each batch
        assertEquals(
            listOf(
                null,
                today.minusDays(16).toString(),
                today.minusDays(9).toString(),
                today.minusDays(2).toString()
            ),
            observedWatermarksBeforeEachPost
        )
        assertEquals(today.minusDays(1).toString(), store.snapshot().webhooks.single().lastFinalizedDate)
        assertEquals(4, store.snapshot().deliveryLogs.size)

        // ActiveSyncState tracked batch progress during multi-batch delivery
        assertEquals(
            listOf(
                ActiveSyncState(SyncTrigger.BACKFILL, "wh-1", currentBatch = 1, totalBatches = 4, daysDelivered = 0, totalDays = 23),
                ActiveSyncState(SyncTrigger.BACKFILL, "wh-1", currentBatch = 2, totalBatches = 4, daysDelivered = 7, totalDays = 23),
                ActiveSyncState(SyncTrigger.BACKFILL, "wh-1", currentBatch = 3, totalBatches = 4, daysDelivered = 14, totalDays = 23),
                ActiveSyncState(SyncTrigger.BACKFILL, "wh-1", currentBatch = 4, totalBatches = 4, daysDelivered = 21, totalDays = 23)
            ),
            observedActiveStates
        )
        assertNull(coordinator.activeSyncState.value)
    }

    @Test
    fun `mid-backfill failure on batch 2 of 4 keeps batch 1 watermark, stops batches 3-4, and isolates other webhooks`() = runTest {
        val earliest = today.minusDays(22)
        val allDates = (22L downTo 0L).map { today.minusDays(it) }
        val snapshots = allDates.associateWith { date ->
            sampleSnapshot(date = date, isFinal = date.isBefore(today), foregroundMs = 15_000L)
        }

        // Hook A needs 23 days (4 batches: 7, 7, 7, 2) and fails on batch 2
        val hookA = webhook(
            id = "wh-a",
            name = "Hook A",
            url = "https://a.example.com/hook",
            lastFinalizedDate = today.minusDays(23).toString()
        )
        // Hook B needs 10 days (2 batches: 7, 3) and succeeds completely
        val hookB = webhook(
            id = "wh-b",
            name = "Hook B",
            url = "https://b.example.com/hook",
            lastFinalizedDate = today.minusDays(10).toString()
        )

        val store = FakeSettingsStore(baseSettings(hookA, hookB))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Success(earliest),
            snapshotsByDate = snapshots
        )

        var hookAPostCount = 0
        val sender = FakeWebhookSender { post ->
            if (post.url == hookA.url) {
                hookAPostCount++
                if (hookAPostCount == 2) {
                    WebhookDeliveryResult.RetryableFailure(
                        httpCode = 500,
                        durationMs = 30L,
                        summary = "Server returned HTTP 500."
                    )
                } else {
                    WebhookDeliveryResult.Success(httpCode = 200, durationMs = 20L)
                }
            } else {
                WebhookDeliveryResult.Success(httpCode = 200, durationMs = 15L)
            }
        }

        var seq = 0
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "iso-${++seq}" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSyncAll(SyncTrigger.MANUAL, zone)

        assertEquals(1, outcome.succeededCount)
        assertEquals(1, outcome.failedCount)
        assertTrue(outcome.hasAnyFailure)
        assertTrue(outcome.shouldRetry)

        // Hook A sent only batches 1 and 2 (stopped before 3 & 4); Hook B still sent both of its batches
        assertEquals(2, sender.posts.count { it.url == hookA.url })
        assertEquals(2, sender.posts.count { it.url == hookB.url })

        val resultA = outcome.results.first { it.webhookId == "wh-a" }
        assertEquals(DeliveryOutcome.RETRYABLE_FAILURE, resultA.outcome)
        assertTrue(resultA.shouldRetry)
        assertEquals(7, resultA.daysDelivered)
        assertEquals(23, resultA.totalDays)
        assertEquals(1, resultA.batchesCompleted)
        assertEquals(4, resultA.totalBatches)
        assertTrue(resultA.summary.contains("7/23"))
        assertTrue(resultA.summary.contains("batch 2/4"))

        val resultB = outcome.results.first { it.webhookId == "wh-b" }
        assertEquals(DeliveryOutcome.SUCCESS, resultB.outcome)
        assertEquals(10, resultB.daysDelivered)
        assertEquals(2, resultB.batchesCompleted)

        // Hook A kept batch 1's committed watermark; Hook B advanced all the way to yesterday
        val updated = store.snapshot()
        assertEquals(today.minusDays(16).toString(), updated.webhooks.first { it.id == "wh-a" }.lastFinalizedDate)
        assertEquals(today.minusDays(1).toString(), updated.webhooks.first { it.id == "wh-b" }.lastFinalizedDate)
    }

    @Test
    fun `AUTO and MANUAL catch-up recovers 15-day-old watermark beyond 7 days while null watermark sends today only`() = runTest {
        val earliest = today.minusDays(30)
        val allDates = (15L downTo 0L).map { today.minusDays(it) }
        val snapshots = allDates.associateWith { date ->
            sampleSnapshot(date = date, isFinal = date.isBefore(today), foregroundMs = 12_000L)
        }

        for (trigger in listOf(SyncTrigger.AUTO, SyncTrigger.MANUAL)) {
            val staleHook = webhook(
                id = "wh-stale",
                name = "Stale Hook",
                url = "https://stale.example.com/hook",
                lastFinalizedDate = today.minusDays(15).toString() // needs 14 past days + today = 15 days (3 batches: 7, 7, 1)
            )
            val freshHook = webhook(
                id = "wh-fresh",
                name = "Fresh Hook",
                url = "https://fresh.example.com/hook",
                lastFinalizedDate = null // first-run invariant: today only
            )

            val store = FakeSettingsStore(baseSettings(staleHook, freshHook))
            val usageSource = FakeUsageDataSource(
                probeResult = RetentionProbeResult.Success(earliest),
                snapshotsByDate = snapshots
            )
            val sender = FakeWebhookSender()
            var seq = 0
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs },
                idGenerator = { "catchup-${++seq}" },
                androidSdk = 36,
                appVersion = "1.0.0"
            )

            val outcome = coordinator.runSyncAll(trigger, zone)
            assertEquals(2, outcome.succeededCount)
            assertFalse(outcome.hasAnyFailure)

            val stalePosts = sender.posts.filter { it.url == staleHook.url }
            val freshPosts = sender.posts.filter { it.url == freshHook.url }

            assertEquals(3, stalePosts.size)
            val staleSentDates = stalePosts.flatMap { post ->
                json.parseToJsonElement(post.jsonBody).jsonObject["days"]?.jsonArray!!
                    .map { it.jsonObject["date"]?.jsonPrimitive?.content!! }
            }
            val expectedStaleDates = (14L downTo 0L).map { today.minusDays(it).toString() }
            assertEquals(expectedStaleDates, staleSentDates)

            assertEquals(1, freshPosts.size)
            val freshSentDates = json.parseToJsonElement(freshPosts.single().jsonBody)
                .jsonObject["days"]?.jsonArray!!
                .map { it.jsonObject["date"]?.jsonPrimitive?.content!! }
            assertEquals(listOf(today.toString()), freshSentDates)

            assertEquals(today.minusDays(1).toString(), store.snapshot().webhooks.first { it.id == "wh-stale" }.lastFinalizedDate)
            assertEquals(today.minusDays(1).toString(), store.snapshot().webhooks.first { it.id == "wh-fresh" }.lastFinalizedDate)
        }
    }

    @Test
    fun `wire payload serializes dataSource as events and daily_stats while keeping schemaVersion 1`() = runTest {
        val dMinus10 = today.minusDays(10)
        val dMinus1 = today.minusDays(1)

        val store = FakeSettingsStore(baseSettings(webhook(id = "wh-1")))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Success(
                earliestRetainedDate = dMinus10,
                earliestEventDate = dMinus1,
                earliestDailyStatsDate = dMinus10
            ),
            snapshotsByDate = mapOf(
                dMinus10 to sampleSnapshot(dMinus10, isFinal = true, foregroundMs = 20_000L, dataSource = SnapshotDataSource.DAILY_STATS),
                dMinus1 to sampleSnapshot(dMinus1, isFinal = true, foregroundMs = 30_000L, dataSource = SnapshotDataSource.EVENTS),
                today to sampleSnapshot(today, isFinal = false, foregroundMs = 5_000L, dataSource = SnapshotDataSource.EVENTS)
            ) + (9L downTo 2L).associate { offset ->
                val d = today.minusDays(offset)
                d to emptySnapshot(d, isFinal = true)
            }
        )
        val sender = FakeWebhookSender()
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "ds-sync-1" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSyncWebhook("wh-1", SyncTrigger.BACKFILL, zone)
        assertEquals(1, outcome.succeededCount)
        assertEquals(1, sender.posts.size)

        val payloadObj = json.parseToJsonElement(sender.posts.single().jsonBody).jsonObject
        assertEquals("1", payloadObj["schemaVersion"]?.jsonPrimitive?.content)

        val days = payloadObj["days"]?.jsonArray!!
        assertEquals(3, days.size)
        assertEquals(dMinus10.toString(), days[0].jsonObject["date"]?.jsonPrimitive?.content)
        assertEquals("daily_stats", days[0].jsonObject["dataSource"]?.jsonPrimitive?.content)
        assertEquals(dMinus1.toString(), days[1].jsonObject["date"]?.jsonPrimitive?.content)
        assertEquals("events", days[1].jsonObject["dataSource"]?.jsonPrimitive?.content)
        assertEquals(today.toString(), days[2].jsonObject["date"]?.jsonPrimitive?.content)
        assertEquals("events", days[2].jsonObject["dataSource"]?.jsonPrimitive?.content)
    }

    @Test
    fun `prefetchedProbe skips redundant probeEarliestRetainedDate call and forwards earliestEventDate`() = runTest {
        val earliestDaily = today.minusDays(14)
        val earliestEvent = today.minusDays(4)
        val allDates = (14L downTo 0L).map { today.minusDays(it) }
        val snapshots = allDates.associateWith { date ->
            val source = if (date.isBefore(earliestEvent)) {
                SnapshotDataSource.DAILY_STATS
            } else {
                SnapshotDataSource.EVENTS
            }
            sampleSnapshot(date = date, isFinal = date.isBefore(today), foregroundMs = 15_000L, dataSource = source)
        }

        val store = FakeSettingsStore(baseSettings(webhook(id = "wh-1")))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Error("Should not be called when prefetchedProbe is supplied"),
            snapshotsByDate = snapshots
        )
        val sender = FakeWebhookSender()
        var seq = 0
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "prefetch-${++seq}" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val prefetched = RetentionProbeResult.Success(
            earliestRetainedDate = earliestDaily,
            earliestEventDate = earliestEvent,
            earliestDailyStatsDate = earliestDaily
        )
        val outcome = coordinator.runSyncWebhook(
            webhookId = "wh-1",
            trigger = SyncTrigger.BACKFILL,
            zoneId = zone,
            prefetchedProbe = prefetched
        )

        assertEquals(1, outcome.succeededCount)
        assertEquals(0, usageSource.probeCalls)
        assertEquals(1, usageSource.readCalls)
        assertEquals(listOf(earliestEvent), usageSource.requestedEarliestEventDates)
        assertEquals(listOf(allDates), usageSource.requestedDateBatches)
    }

    @Test
    fun `records exact wire jsonBody on SUCCESS, RETRYABLE_FAILURE, PERMANENT_FAILURE, and TEST attempts without secrets`() = runTest {
        val secretUrl = "https://hooks.example.com/private-endpoint?token=secret-url-token"
        val secretHeaderValue = "Bearer super-secret-header-token"
        val endpoint = WebhookEndpoint(
            id = "wh-1",
            name = "Primary",
            url = secretUrl,
            headers = listOf(CustomHeader("Authorization", secretHeaderValue)),
            enabled = true
        )
        val usageSource = FakeUsageDataSource(
            snapshotsByDate = mapOf(today to sampleSnapshot(today, isFinal = false, foregroundMs = 15_000L))
        )

        val responses = listOf(
            WebhookDeliveryResult.Success(httpCode = 200, durationMs = 10L) to DeliveryOutcome.SUCCESS,
            WebhookDeliveryResult.RetryableFailure(httpCode = 503, durationMs = 12L, summary = "HTTP 503") to DeliveryOutcome.RETRYABLE_FAILURE,
            WebhookDeliveryResult.PermanentFailure(httpCode = 400, durationMs = 8L, summary = "HTTP 400") to DeliveryOutcome.PERMANENT_FAILURE
        )

        for ((index, pair) in responses.withIndex()) {
            val (response, expectedOutcome) = pair

            // Regular sync attempt
            val syncStore = FakeSettingsStore(baseSettings(endpoint))
            val syncSender = FakeWebhookSender { response }
            val syncCoordinator = SyncCoordinator(
                settingsRepository = syncStore,
                usageStatsReader = usageSource,
                webhookClient = syncSender,
                json = json,
                clockMs = { fixedNowMs },
                idGenerator = { "sync-cap-$index" },
                androidSdk = 36,
                appVersion = "1.0.0"
            )
            syncCoordinator.runSyncAll(SyncTrigger.MANUAL, zone)

            val syncEntry = syncStore.snapshot().deliveryLogs.single()
            assertEquals(expectedOutcome, syncEntry.outcome)
            val capturedSyncJson = syncStore.recordedPayloadsByEntryId["sync-cap-$index"]
            assertEquals(syncSender.posts.single().jsonBody, capturedSyncJson)
            assertFalse(capturedSyncJson!!.contains(secretUrl))
            assertFalse(capturedSyncJson.contains("secret-url-token"))
            assertFalse(capturedSyncJson.contains(secretHeaderValue))

            // TEST attempt
            val testStore = FakeSettingsStore(baseSettings(endpoint))
            val testSender = FakeWebhookSender { response }
            val testCoordinator = SyncCoordinator(
                settingsRepository = testStore,
                usageStatsReader = usageSource,
                webhookClient = testSender,
                json = json,
                clockMs = { fixedNowMs },
                idGenerator = { "test-cap-$index" },
                androidSdk = 36,
                appVersion = "1.0.0"
            )
            testCoordinator.runTestWebhook("wh-1", zone)

            val testEntry = testStore.snapshot().deliveryLogs.single()
            assertEquals(SyncTrigger.TEST, testEntry.trigger)
            assertEquals(expectedOutcome, testEntry.outcome)
            val capturedTestJson = testStore.recordedPayloadsByEntryId["test-cap-$index"]
            assertEquals(testSender.posts.single().jsonBody, capturedTestJson)
            assertFalse(capturedTestJson!!.contains(secretUrl))
            assertFalse(capturedTestJson.contains(secretHeaderValue))
        }
    }

    @Test
    fun `omits sentPayloadJson on pre-flight failures before payload construction`() = runTest {
        // 1. USER_LOCKED
        val lockedStore = FakeSettingsStore(baseSettings(webhook(id = "wh-1")))
        val lockedCoordinator = SyncCoordinator(
            settingsRepository = lockedStore,
            usageStatsReader = FakeUsageDataSource(forcedReadResult = UsageReadResult.UserLocked),
            webhookClient = FakeWebhookSender(),
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "pre-locked" }
        )
        lockedCoordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        assertTrue(lockedStore.recordedPayloadsByEntryId.containsKey("pre-locked"))
        assertNull(lockedStore.recordedPayloadsByEntryId["pre-locked"])

        // 2. Invalid URL (sync and test)
        val invalidHook = webhook(id = "wh-bad", url = "ftp://invalid.example.com/hook")
        val invalidSyncStore = FakeSettingsStore(baseSettings(invalidHook))
        val invalidSyncCoordinator = SyncCoordinator(
            settingsRepository = invalidSyncStore,
            usageStatsReader = FakeUsageDataSource(),
            webhookClient = FakeWebhookSender(),
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "pre-invalid-sync" }
        )
        invalidSyncCoordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        assertTrue(invalidSyncStore.recordedPayloadsByEntryId.containsKey("pre-invalid-sync"))
        assertNull(invalidSyncStore.recordedPayloadsByEntryId["pre-invalid-sync"])

        val invalidTestStore = FakeSettingsStore(baseSettings(invalidHook))
        val invalidTestCoordinator = SyncCoordinator(
            settingsRepository = invalidTestStore,
            usageStatsReader = FakeUsageDataSource(),
            webhookClient = FakeWebhookSender(),
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "pre-invalid-test" }
        )
        invalidTestCoordinator.runTestWebhook("wh-bad", zone)
        assertTrue(invalidTestStore.recordedPayloadsByEntryId.containsKey("pre-invalid-test"))
        assertNull(invalidTestStore.recordedPayloadsByEntryId["pre-invalid-test"])

        // 3. Corrupted credentials (sync and test)
        val corruptedStore = FakeSettingsStore(AppSettings(credentialsCorrupted = true, deviceId = "dev-1"))
        val corruptedCoordinator = SyncCoordinator(
            settingsRepository = corruptedStore,
            usageStatsReader = FakeUsageDataSource(),
            webhookClient = FakeWebhookSender(),
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "pre-corrupt" }
        )
        corruptedCoordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        assertTrue(corruptedStore.recordedPayloadsByEntryId.containsKey("pre-corrupt"))
        assertNull(corruptedStore.recordedPayloadsByEntryId["pre-corrupt"])

        // 4. Permission missing
        val permStore = FakeSettingsStore(baseSettings(webhook(id = "wh-1")))
        val permCoordinator = SyncCoordinator(
            settingsRepository = permStore,
            usageStatsReader = FakeUsageDataSource(forcedReadResult = UsageReadResult.PermissionMissing),
            webhookClient = FakeWebhookSender(),
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "pre-perm" }
        )
        permCoordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        assertTrue(permStore.recordedPayloadsByEntryId.containsKey("pre-perm"))
        assertNull(permStore.recordedPayloadsByEntryId["pre-perm"])

        // 5. Usage read error
        val readErrStore = FakeSettingsStore(baseSettings(webhook(id = "wh-1")))
        val readErrCoordinator = SyncCoordinator(
            settingsRepository = readErrStore,
            usageStatsReader = FakeUsageDataSource(forcedReadResult = UsageReadResult.Error("boom")),
            webhookClient = FakeWebhookSender(),
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "pre-read-err" }
        )
        readErrCoordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        assertTrue(readErrStore.recordedPayloadsByEntryId.containsKey("pre-read-err"))
        assertNull(readErrStore.recordedPayloadsByEntryId["pre-read-err"])

        // 6. No enabled webhooks
        val emptyStore = FakeSettingsStore(baseSettings(webhook(id = "wh-off", enabled = false)))
        val emptyCoordinator = SyncCoordinator(
            settingsRepository = emptyStore,
            usageStatsReader = FakeUsageDataSource(),
            webhookClient = FakeWebhookSender(),
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "pre-empty" }
        )
        emptyCoordinator.runSyncAll(SyncTrigger.MANUAL, zone)
        assertTrue(emptyStore.recordedPayloadsByEntryId.containsKey("pre-empty"))
        assertNull(emptyStore.recordedPayloadsByEntryId["pre-empty"])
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

    private fun sampleSnapshot(
        date: LocalDate,
        isFinal: Boolean,
        foregroundMs: Long,
        dataSource: SnapshotDataSource = SnapshotDataSource.EVENTS
    ): DailyUsageSnapshot {
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = minOf(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), fixedNowMs)
        return DailyUsageSnapshot(
            date = date.toString(),
            timezone = zone.id,
            windowStartMs = start,
            windowEndMs = end,
            isFinal = isFinal,
            totalScreenOnMs = if (dataSource == SnapshotDataSource.DAILY_STATS) 0L else foregroundMs + 2_000L,
            totalAppForegroundMs = foregroundMs,
            screenOnCount = if (dataSource == SnapshotDataSource.DAILY_STATS) 0 else 1,
            unlockCount = if (dataSource == SnapshotDataSource.DAILY_STATS) 0 else 1,
            hadObservedData = true,
            apps = listOf(
                AppUsageSummary(
                    packageName = "com.app.sample",
                    appName = "Sample",
                    foregroundMs = foregroundMs,
                    launchCount = if (dataSource == SnapshotDataSource.DAILY_STATS) 0 else 1,
                    lastUsedMs = end,
                    isLaunchable = true
                )
            ),
            dataSource = dataSource
        )
    }
}
