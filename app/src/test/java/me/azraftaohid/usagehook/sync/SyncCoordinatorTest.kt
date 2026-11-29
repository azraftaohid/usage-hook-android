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
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.WebhookCredentials
import me.azraftaohid.usagehook.usage.AppUsageSummary
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.RawEventsExportResult
import me.azraftaohid.usagehook.usage.RetentionProbeResult
import me.azraftaohid.usagehook.usage.UsageDataSource
import me.azraftaohid.usagehook.usage.UsageReadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

class SyncCoordinatorTest {

    private class FakeSettingsStore(initial: AppSettings) : SettingsStore {
        private val state = MutableStateFlow(initial)
        override val settingsFlow: Flow<AppSettings> = state.asStateFlow()

        override suspend fun ensureInitialized() = Unit

        override suspend fun getCurrentSettings(): AppSettings = state.value

        override suspend fun saveWebhookUrl(url: String) {
            val trimmed = url.trim()
            val changed = state.value.credentials.webhookUrl != trimmed
            state.value = state.value.copy(
                credentials = state.value.credentials.copy(webhookUrl = trimmed),
                credentialsCorrupted = false,
                lastFinalizedDate = if (changed) null else state.value.lastFinalizedDate
            )
        }

        override suspend fun saveHeaders(headers: List<CustomHeader>) {
            state.value = state.value.copy(
                credentials = state.value.credentials.copy(headers = headers),
                credentialsCorrupted = false
            )
        }

        override suspend fun resetCorruptedCredentials() {
            state.value = state.value.copy(
                credentials = WebhookCredentials(),
                credentialsCorrupted = false
            )
        }

        override suspend fun setDeviceLabel(label: String) {
            state.value = state.value.copy(deviceLabel = label)
        }

        override suspend fun setAllowInsecureHttp(enabled: Boolean) {
            state.value = state.value.copy(allowInsecureHttp = enabled)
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

        override suspend fun recordSyncOutcome(
            entry: DeliveryLogEntry,
            newLastFinalizedDate: String?,
            syncedAtMs: Long?
        ) {
            val updatedLogs = (listOf(entry) + state.value.deliveryLogs).take(20)
            val currentWatermark = state.value.lastFinalizedDate
            val nextWatermark = if (
                newLastFinalizedDate != null &&
                (currentWatermark == null || newLastFinalizedDate > currentWatermark)
            ) {
                newLastFinalizedDate
            } else {
                currentWatermark
            }
            state.value = state.value.copy(
                deliveryLogs = updatedLogs,
                lastFinalizedDate = nextWatermark,
                lastSyncedAtMs = syncedAtMs ?: state.value.lastSyncedAtMs
            )
        }

        override suspend fun clearDeliveryLogs() {
            state.value = state.value.copy(deliveryLogs = emptyList())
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
            val allowInsecureHttp: Boolean,
            val deliveryId: String,
            val customHeaders: List<CustomHeader>,
            val jsonBody: String
        )

        val posts = mutableListOf<RecordedPost>()

        override suspend fun postJson(
            url: String,
            allowInsecureHttp: Boolean,
            deliveryId: String,
            customHeaders: List<CustomHeader>,
            jsonBody: String
        ): WebhookDeliveryResult {
            val post = RecordedPost(url, allowInsecureHttp, deliveryId, customHeaders, jsonBody)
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

    private fun baseSettings(lastFinalizedDate: String? = null) = AppSettings(
        credentials = WebhookCredentials(
            webhookUrl = "https://hooks.example.com/usage",
            headers = listOf(CustomHeader("X-API-Key", "secret"))
        ),
        deviceId = "dev-123",
        deviceLabel = "Pixel 9",
        lastFinalizedDate = lastFinalizedDate
    )

    @Test
    fun `first run with null watermark syncs today only and advances lastFinalizedDate to yesterday on 200`() = runTest {
        val store = FakeSettingsStore(baseSettings(lastFinalizedDate = null))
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

        val outcome = coordinator.runSync(SyncTrigger.MANUAL, zone)
        assertTrue(outcome is SyncOutcome.Success)
        assertEquals(0, usageSource.probeCalls)
        assertEquals(listOf(listOf(today)), usageSource.requestedDateBatches)
        assertEquals(1, sender.posts.size)

        val payloadObj = json.parseToJsonElement(sender.posts[0].jsonBody).jsonObject
        val days = payloadObj["days"]?.jsonArray!!
        assertEquals(1, days.size)
        assertEquals(today.toString(), days[0].jsonObject["date"]?.jsonPrimitive?.content)
        assertEquals("false", days[0].jsonObject["isFinal"]?.jsonPrimitive?.content)

        val updated = store.snapshot()
        assertEquals(today.minusDays(1).toString(), updated.lastFinalizedDate)
        assertEquals(fixedNowMs, updated.lastSyncedAtMs)
        assertEquals(1, updated.deliveryLogs.size)
    }

    @Test
    fun `multi-day catch-up skips pruned days and zero-data past days then advances watermark on 200`() = runTest {
        val lastFinalized = today.minusDays(4) // 2026-11-25 -> unfinalized past start would be 11-26
        val earliestRetained = today.minusDays(2) // 2026-11-27 (11-26 pruned)
        val zeroDataDay = today.minusDays(2) // 2026-11-27 has hadObservedData = false
        val activeYesterday = today.minusDays(1) // 2026-11-28 has hadObservedData = true

        val store = FakeSettingsStore(baseSettings(lastFinalizedDate = lastFinalized.toString()))
        val usageSource = FakeUsageDataSource(
            probeResult = RetentionProbeResult.Success(earliestRetained),
            snapshotsByDate = mapOf(
                zeroDataDay to emptySnapshot(zeroDataDay, isFinal = true),
                activeYesterday to sampleSnapshot(activeYesterday, isFinal = true, foregroundMs = 45_000L),
                today to emptySnapshot(today, isFinal = false)
            )
        )
        val sender = FakeWebhookSender()
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = sender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "sync-catchup" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSync(SyncTrigger.SCHEDULED, zone)
        assertTrue(outcome is SyncOutcome.Success)
        assertEquals(1, usageSource.probeCalls)
        assertEquals(listOf(listOf(zeroDataDay, activeYesterday, today)), usageSource.requestedDateBatches)

        val payloadObj = json.parseToJsonElement(sender.posts[0].jsonBody).jsonObject
        val sentDates = payloadObj["days"]?.jsonArray!!.map {
            it.jsonObject["date"]?.jsonPrimitive?.content
        }
        assertEquals(listOf(activeYesterday.toString(), today.toString()), sentDates)
        assertEquals(activeYesterday.toString(), store.snapshot().lastFinalizedDate)
    }

    @Test
    fun `500, 401, 302, UserLocked, and TEST ping do NOT advance lastFinalizedDate`() = runTest {
        val initialWatermark = today.minusDays(3).toString()

        // 500, 401, 302 HTTP failures
        val failureResults = listOf(
            WebhookDeliveryResult.RetryableFailure(httpCode = 500, durationMs = 15L, summary = "HTTP 500") to true,
            WebhookDeliveryResult.PermanentFailure(httpCode = 401, durationMs = 15L, summary = "HTTP 401") to false,
            WebhookDeliveryResult.PermanentFailure(httpCode = 302, durationMs = 15L, summary = "Redirect 302") to false
        )

        for ((deliveryResult, expectedRetry) in failureResults) {
            val store = FakeSettingsStore(baseSettings(lastFinalizedDate = initialWatermark))
            val usageSource = FakeUsageDataSource(
                probeResult = RetentionProbeResult.Success(today.minusDays(1)),
                snapshotsByDate = mapOf(
                    today.minusDays(1) to sampleSnapshot(today.minusDays(1), isFinal = true, foregroundMs = 5_000L),
                    today to sampleSnapshot(today, isFinal = false, foregroundMs = 2_000L)
                )
            )
            val sender = FakeWebhookSender { deliveryResult }
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs },
                idGenerator = { "sync-err" },
                androidSdk = 36,
                appVersion = "1.0.0"
            )

            val outcome = coordinator.runSync(SyncTrigger.MANUAL, zone)
            assertTrue(outcome is SyncOutcome.Failure)
            assertEquals(expectedRetry, (outcome as SyncOutcome.Failure).shouldRetry)
            assertEquals(initialWatermark, store.snapshot().lastFinalizedDate)
            assertNull(store.snapshot().lastSyncedAtMs)
        }

        // UserLocked on retention probe and snapshot read
        for (lockedOnProbe in listOf(true, false)) {
            val store = FakeSettingsStore(baseSettings(lastFinalizedDate = initialWatermark))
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

            val outcome = coordinator.runSync(SyncTrigger.SCHEDULED, zone)
            assertTrue(outcome is SyncOutcome.Skipped)
            assertTrue((outcome as SyncOutcome.Skipped).shouldRetry)
            assertEquals(0, sender.posts.size)
            assertEquals(initialWatermark, store.snapshot().lastFinalizedDate)
        }

        // TEST ping does NOT read usage stats and does NOT advance watermark
        val testStore = FakeSettingsStore(baseSettings(lastFinalizedDate = initialWatermark))
        val testUsageSource = FakeUsageDataSource()
        val testSender = FakeWebhookSender()
        val testCoordinator = SyncCoordinator(
            settingsRepository = testStore,
            usageStatsReader = testUsageSource,
            webhookClient = testSender,
            json = json,
            clockMs = { fixedNowMs },
            idGenerator = { "test-uuid-1" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val testOutcome = testCoordinator.runTest(zone)
        assertTrue(testOutcome is SyncOutcome.Success)
        assertEquals(0, testUsageSource.probeCalls)
        assertEquals(0, testUsageSource.readCalls)
        assertEquals(1, testSender.posts.size)
        assertEquals(initialWatermark, testStore.snapshot().lastFinalizedDate)
        assertNull(testStore.snapshot().lastSyncedAtMs)
    }

    @Test
    fun `HISTORY trigger sends all retained days with observed data plus today`() = runTest {
        val dMinus3 = today.minusDays(3)
        val dMinus2 = today.minusDays(2)
        val dMinus1 = today.minusDays(1)

        val store = FakeSettingsStore(baseSettings(lastFinalizedDate = dMinus1.toString()))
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
            idGenerator = { "sync-history" },
            androidSdk = 36,
            appVersion = "1.0.0"
        )

        val outcome = coordinator.runSync(SyncTrigger.HISTORY, zone)
        assertTrue(outcome is SyncOutcome.Success)
        assertEquals(1, usageSource.probeCalls)
        assertEquals(listOf(listOf(dMinus3, dMinus2, dMinus1, today)), usageSource.requestedDateBatches)

        val sentDates = json.parseToJsonElement(sender.posts[0].jsonBody)
            .jsonObject["days"]?.jsonArray!!.map { it.jsonObject["date"]?.jsonPrimitive?.content }
        assertEquals(listOf(dMinus3.toString(), dMinus1.toString(), today.toString()), sentDates)
    }

    @Test
    fun `each sync and test attempt generates a distinct syncId`() = runTest {
        val store = FakeSettingsStore(baseSettings())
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

        coordinator.runSync(SyncTrigger.MANUAL, zone)
        coordinator.runSync(SyncTrigger.MANUAL, zone)
        coordinator.runTest(zone)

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
        val store = FakeSettingsStore(baseSettings())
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

        val job1 = async(Dispatchers.Default) { coordinator.runSync(SyncTrigger.MANUAL, zone) }
        firstStarted.await()

        val job2 = async(Dispatchers.Default) { coordinator.runSync(SyncTrigger.SCHEDULED, zone) }
        releaseFirst.complete(Unit)

        val results = awaitAll(job1, job2)
        assertTrue(results.all { it is SyncOutcome.Success })
        assertEquals(1, maxConcurrent.get())
        assertEquals(2, sender.posts.size)
    }

    @Test
    fun `UsageSyncWorker maps SyncOutcome and runAttemptCount to expected WorkManager Results`() {
        val dummyEntry = DeliveryLogEntry(
            id = "id-1",
            timestampMs = 1_000L,
            trigger = SyncTrigger.SCHEDULED,
            success = true
        )

        assertEquals(
            ListenableWorker.Result.success(),
            UsageSyncWorker.mapOutcomeToWorkResult(SyncOutcome.Success(dummyEntry), runAttemptCount = 0)
        )

        assertEquals(
            ListenableWorker.Result.retry(),
            UsageSyncWorker.mapOutcomeToWorkResult(
                SyncOutcome.Failure(dummyEntry.copy(success = false), shouldRetry = true),
                runAttemptCount = 0
            )
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            UsageSyncWorker.mapOutcomeToWorkResult(
                SyncOutcome.Failure(dummyEntry.copy(success = false), shouldRetry = true),
                runAttemptCount = 2
            )
        )
        assertEquals(
            ListenableWorker.Result.failure(),
            UsageSyncWorker.mapOutcomeToWorkResult(
                SyncOutcome.Failure(dummyEntry.copy(success = false), shouldRetry = true),
                runAttemptCount = 3
            )
        )
        assertEquals(
            ListenableWorker.Result.failure(),
            UsageSyncWorker.mapOutcomeToWorkResult(
                SyncOutcome.Failure(dummyEntry.copy(success = false), shouldRetry = false),
                runAttemptCount = 0
            )
        )

        assertEquals(
            ListenableWorker.Result.retry(),
            UsageSyncWorker.mapOutcomeToWorkResult(
                SyncOutcome.Skipped(reason = "Locked", shouldRetry = true),
                runAttemptCount = 1
            )
        )
        assertEquals(
            ListenableWorker.Result.success(),
            UsageSyncWorker.mapOutcomeToWorkResult(
                SyncOutcome.Skipped(reason = "Locked", shouldRetry = true),
                runAttemptCount = 3
            )
        )
        assertEquals(
            ListenableWorker.Result.success(),
            UsageSyncWorker.mapOutcomeToWorkResult(
                SyncOutcome.Skipped(reason = "No URL", shouldRetry = false),
                runAttemptCount = 0
            )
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
