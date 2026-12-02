package me.azraftaohid.usagehook.ui.webhooks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.CustomHeader
import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsRepository
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.data.WebhookEndpoint
import me.azraftaohid.usagehook.sync.ActiveSyncState
import me.azraftaohid.usagehook.sync.SyncCoordinator
import me.azraftaohid.usagehook.sync.WebhookDeliveryResult
import me.azraftaohid.usagehook.sync.WebhookSender
import me.azraftaohid.usagehook.usage.AppUsageSummary
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.RawEventsExportResult
import me.azraftaohid.usagehook.usage.RetentionProbeResult
import me.azraftaohid.usagehook.usage.UsageDataSource
import me.azraftaohid.usagehook.usage.UsageReadResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class WebhooksViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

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
            val idx = list.indexOfFirst { it.id == webhookId }
            if (idx >= 0) {
                val existing = list[idx]
                val urlChanged = existing.url != cleanUrl
                list[idx] = existing.copy(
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
            val updatedLogs = (listOf(entry) + state.value.deliveryLogs)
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
            state.value = state.value.copy(deliveryLogs = emptyList())
        }

        override suspend fun readDeliveryPayload(entryId: String): String? = null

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

    private class FakeUsageDataSource(
        var probeResult: RetentionProbeResult = RetentionProbeResult.Success(LocalDate.of(2026, 11, 25))
    ) : UsageDataSource {
        var probeCalls = 0
        val requestedEarliestEventDates = mutableListOf<LocalDate?>()

        override fun probeEarliestRetainedDate(
            nowMs: Long,
            zoneId: ZoneId
        ): RetentionProbeResult {
            probeCalls++
            return probeResult
        }

        override fun readSnapshotsForDates(
            dates: List<LocalDate>,
            zoneId: ZoneId,
            nowMs: Long,
            earliestEventDate: LocalDate?
        ): UsageReadResult {
            requestedEarliestEventDates.add(earliestEventDate)
            val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            val snapshots = dates.map { date ->
                val startMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val endMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                DailyUsageSnapshot(
                    date = date.toString(),
                    timezone = zoneId.id,
                    windowStartMs = startMs,
                    windowEndMs = minOf(endMs, nowMs),
                    isFinal = date.isBefore(today),
                    totalScreenOnMs = 60_000L,
                    totalAppForegroundMs = 45_000L,
                    screenOnCount = 1,
                    unlockCount = 1,
                    hadObservedData = true,
                    apps = listOf(
                        AppUsageSummary(
                            packageName = "com.example.app",
                            appName = "Example",
                            foregroundMs = 45_000L,
                            launchCount = 1,
                            lastUsedMs = startMs + 10_000L,
                            isLaunchable = true
                        )
                    )
                )
            }
            return UsageReadResult.Success(snapshots)
        }

        override fun readTodayTotalMs(zoneId: ZoneId, nowMs: Long): Long = 45_000L

        override fun readRawEventsForDebugExport(nowMs: Long): RawEventsExportResult =
            RawEventsExportResult.Success("{}", 0)
    }

    private class FakeWebhookSender : WebhookSender {
        val postedUrls = mutableListOf<String>()
        var blockGate: CompletableDeferred<Unit>? = null
        var onBeforePost: (suspend (Int) -> Unit)? = null
        var responseForUrl: (String) -> WebhookDeliveryResult = {
            WebhookDeliveryResult.Success(httpCode = 200, durationMs = 25L)
        }

        override suspend fun postJson(
            url: String,
            deliveryId: String,
            customHeaders: List<CustomHeader>,
            jsonBody: String,
            allConfiguredUrls: Collection<String>
        ): WebhookDeliveryResult {
            onBeforePost?.invoke(postedUrls.size)
            blockGate?.await()
            postedUrls.add(url)
            return responseForUrl(url)
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `saveWebhook validates name, url, and headers and saves valid cleartext http endpoint`() =
        runTest(testDispatcher) {
            val store = FakeSettingsStore(AppSettings(deviceId = "dev-1", deviceLabel = "Pixel"))
            val usageSource = FakeUsageDataSource()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = FakeWebhookSender(),
                json = json
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }

            assertTrue(
                vm.saveWebhook(
                    name = "   ",
                    url = "https://example.com/hook",
                    headers = emptyList(),
                    enabled = true
                ) is ValidationResult.Invalid
            )
            assertTrue(
                vm.saveWebhook(
                    name = "Local",
                    url = "ftp://example.com/hook",
                    headers = emptyList(),
                    enabled = true
                ) is ValidationResult.Invalid
            )
            assertTrue(
                vm.saveWebhook(
                    name = "Local",
                    url = "http://192.168.1.50:8080/usage",
                    headers = listOf(CustomHeader("Host", "evil.com")),
                    enabled = true
                ) is ValidationResult.Invalid
            )

            val result = vm.saveWebhook(
                name = "Home LAN",
                url = "http://192.168.1.50:8080/usage/secret-path",
                headers = listOf(CustomHeader("X-Token", "secret-token-1234")),
                enabled = true
            )
            assertEquals(ValidationResult.Valid, result)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(1, state.webhookItems.size)
            val item = state.webhookItems.first()
            assertEquals("Home LAN", item.endpoint.name)
            assertTrue(item.isCleartextHttp)
            assertEquals("http://192.168.1.50:8080/•••", item.maskedUrl)
            assertEquals("Webhook added.", state.snackbarMessage)
        }

    @Test
    fun `editing webhook URL resets watermark while toggling or deleting updates store`() =
        runTest(testDispatcher) {
            val initialEndpoint = WebhookEndpoint(
                id = "wh-1",
                name = "Primary",
                url = "https://old.example.com/hook",
                enabled = true,
                lastFinalizedDate = "2026-11-29"
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(initialEndpoint)
                )
            )
            val usageSource = FakeUsageDataSource()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = FakeWebhookSender(),
                json = json
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }

            vm.toggleWebhookEnabled("wh-1", false)
            advanceUntilIdle()
            assertFalse(store.snapshot().webhooks.first().enabled)

            val editResult = vm.saveWebhook(
                id = "wh-1",
                name = "Primary Renamed",
                url = "https://new.example.com/hook",
                headers = emptyList(),
                enabled = true
            )
            assertEquals(ValidationResult.Valid, editResult)
            advanceUntilIdle()

            val updated = store.snapshot().webhooks.first()
            assertEquals("Primary Renamed", updated.name)
            assertNull(updated.lastFinalizedDate)
            assertTrue(updated.enabled)
            assertEquals(
                "Webhook updated. Sync watermark reset for new URL.",
                vm.uiState.value.snackbarMessage
            )

            vm.deleteWebhook("wh-1")
            advanceUntilIdle()
            assertTrue(store.snapshot().webhooks.isEmpty())
            assertEquals("Webhook deleted.", vm.uiState.value.snackbarMessage)
        }

    @Test
    fun `test, sync, and backfill actions delegate to SyncCoordinator and update uiState`() =
        runTest(testDispatcher) {
            val endpoint = WebhookEndpoint(
                id = "wh-1",
                name = "Analytics",
                url = "https://hooks.example.com/usage",
                enabled = true
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(endpoint)
                )
            )
            val sender = FakeWebhookSender()
            val fixedNowMs = LocalDate.of(2026, 11, 30)
                .atTime(15, 0)
                .atZone(ZoneId.of("UTC"))
                .toInstant()
                .toEpochMilli()
            val usageSource = FakeUsageDataSource(
                RetentionProbeResult.Success(LocalDate.of(2026, 11, 28))
            )
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            var permission = false
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { permission },
                ioDispatcher = testDispatcher,
                clockMs = { fixedNowMs },
                zoneProvider = { ZoneId.of("UTC") }
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasUsagePermission)

            permission = true
            vm.refreshPermission()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.hasUsagePermission)

            // Gate post to inspect active syncing state
            sender.blockGate = CompletableDeferred()
            vm.testWebhook("wh-1")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isAnySyncActive)
            assertEquals("wh-1", vm.uiState.value.syncingWebhookId)
            assertFalse(vm.uiState.value.isSyncingAll)

            sender.blockGate?.complete(Unit)
            sender.blockGate = null
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isAnySyncActive)
            assertNotNull(vm.uiState.value.webhookItems.first().lastDelivery)
            assertEquals(SyncTrigger.TEST, vm.uiState.value.webhookItems.first().lastDelivery?.trigger)
            assertNull(store.snapshot().webhooks.first().lastFinalizedDate)

            vm.consumeSnackbar()
            vm.syncWebhookNow("wh-1")
            advanceUntilIdle()
            assertEquals(SyncTrigger.MANUAL, vm.uiState.value.webhookItems.first().lastDelivery?.trigger)
            assertEquals(DeliveryOutcome.SUCCESS, vm.uiState.value.webhookItems.first().lastDelivery?.outcome)
            assertNotNull(store.snapshot().webhooks.first().lastFinalizedDate)

            vm.backfillWebhook("wh-1")
            advanceUntilIdle()
            assertEquals(SyncTrigger.BACKFILL, vm.uiState.value.webhookItems.first().lastDelivery?.trigger)
            assertEquals(3, vm.uiState.value.webhookItems.first().lastDelivery?.daysSent)
        }

    @Test
    fun `resetCorruptedCredentials clears corruption flag`() = runTest(testDispatcher) {
        val store = FakeSettingsStore(
            AppSettings(
                deviceId = "dev-1",
                deviceLabel = "Pixel",
                credentialsCorrupted = true
            )
        )
        val usageSource = FakeUsageDataSource()
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = usageSource,
            webhookClient = FakeWebhookSender(),
            json = json
        )
        val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val vm = WebhooksViewModel(
            settingsRepository = store,
            syncCoordinator = coordinator,
            usageStatsReader = usageSource,
            applicationScope = appScope,
            permissionChecker = { true },
            ioDispatcher = testDispatcher
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()
        assertTrue(vm.uiState.value.credentialsCorrupted)

        vm.resetCorruptedCredentials()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.credentialsCorrupted)
        assertFalse(store.snapshot().credentialsCorrupted)
    }

    @Test
    fun `prepareBackfill transitions Loading to Ready with mixed event and daily-stats counts, UserLocked, Error, and dismiss`() =
        runTest(testDispatcher) {
            val zone = ZoneId.of("UTC")
            val fixedNowMs = LocalDate.of(2026, 11, 30)
                .atTime(15, 0)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            val endpoint = WebhookEndpoint(
                id = "wh-1",
                name = "Analytics",
                url = "https://hooks.example.com/usage",
                enabled = true
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(endpoint)
                )
            )
            val usageSource = FakeUsageDataSource(
                probeResult = RetentionProbeResult.Success(
                    earliestRetainedDate = LocalDate.of(2026, 11, 12),
                    earliestEventDate = LocalDate.of(2026, 11, 25),
                    earliestDailyStatsDate = LocalDate.of(2026, 11, 12)
                )
            )
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = FakeWebhookSender(),
                json = json,
                clockMs = { fixedNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher,
                clockMs = { fixedNowMs },
                zoneProvider = { zone }
            )
            val observedProbeStates = mutableListOf<BackfillProbeUiState>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect { state ->
                    if (observedProbeStates.lastOrNull() != state.backfillProbeState) {
                        observedProbeStates.add(state.backfillProbeState)
                    }
                }
            }
            advanceUntilIdle()
            assertEquals(BackfillProbeUiState.Idle, vm.uiState.value.backfillProbeState)

            vm.prepareBackfill("wh-1")
            advanceUntilIdle()

            val ready = vm.uiState.value.backfillProbeState as BackfillProbeUiState.Ready
            assertEquals(
                listOf(BackfillProbeUiState.Idle, BackfillProbeUiState.Loading("wh-1"), ready),
                observedProbeStates
            )
            assertEquals("wh-1", ready.webhookId)
            assertEquals(LocalDate.of(2026, 11, 12), ready.earliestRetainedDate)
            assertEquals(LocalDate.of(2026, 11, 29), ready.rangeEndDate)
            assertEquals(18, ready.pastDaysCount)
            assertEquals(13, ready.summaryOnlyDaysCount)

            vm.dismissBackfillPrompt()
            advanceUntilIdle()
            assertEquals(BackfillProbeUiState.Idle, vm.uiState.value.backfillProbeState)

            // UserLocked probe outcome
            usageSource.probeResult = RetentionProbeResult.UserLocked
            vm.prepareBackfill("wh-1")
            advanceUntilIdle()
            assertEquals(BackfillProbeUiState.UserLocked("wh-1"), vm.uiState.value.backfillProbeState)

            // Error probe outcome
            usageSource.probeResult = RetentionProbeResult.Error("UsageStatsManager failed")
            vm.prepareBackfill("wh-1")
            advanceUntilIdle()
            assertEquals(
                BackfillProbeUiState.Error("wh-1", "UsageStatsManager failed"),
                vm.uiState.value.backfillProbeState
            )

            // Today-only retained case
            usageSource.probeResult = RetentionProbeResult.Success(earliestRetainedDate = null)
            vm.prepareBackfill("wh-1")
            advanceUntilIdle()
            val todayOnly = vm.uiState.value.backfillProbeState as BackfillProbeUiState.Ready
            assertEquals(0, todayOnly.pastDaysCount)
            assertEquals(0, todayOnly.summaryOnlyDaysCount)
            assertNull(todayOnly.rangeEndDate)
        }

    @Test
    fun `multi-batch backfill dismisses prompt, exposes live batch progress via activeSyncState, and shows summary snackbar`() =
        runTest(testDispatcher) {
            val zone = ZoneId.of("UTC")
            val fixedNowMs = LocalDate.of(2026, 11, 30)
                .atTime(15, 0)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            val endpoint = WebhookEndpoint(
                id = "wh-1",
                name = "Analytics",
                url = "https://hooks.example.com/usage",
                enabled = true
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(endpoint)
                )
            )
            // 18 past days (Nov 12..Nov 29) + today (Nov 30) = 19 days -> 3 batches (7, 7, 5)
            val usageSource = FakeUsageDataSource(
                probeResult = RetentionProbeResult.Success(
                    earliestRetainedDate = LocalDate.of(2026, 11, 12),
                    earliestEventDate = LocalDate.of(2026, 11, 25),
                    earliestDailyStatsDate = LocalDate.of(2026, 11, 12)
                )
            )
            val batchGates = listOf(
                CompletableDeferred<Unit>(),
                CompletableDeferred<Unit>(),
                CompletableDeferred<Unit>()
            )
            val sender = FakeWebhookSender().apply {
                onBeforePost = { index -> batchGates[index].await() }
            }
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher,
                clockMs = { fixedNowMs },
                zoneProvider = { zone }
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            vm.prepareBackfill("wh-1")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.backfillProbeState is BackfillProbeUiState.Ready)

            vm.backfillWebhook("wh-1")
            advanceUntilIdle()

            // Prompt dismissed immediately, batch 1/3 in flight
            assertEquals(BackfillProbeUiState.Idle, vm.uiState.value.backfillProbeState)
            assertEquals(
                ActiveSyncState(
                    trigger = SyncTrigger.BACKFILL,
                    webhookId = "wh-1",
                    currentBatch = 1,
                    totalBatches = 3,
                    daysDelivered = 0,
                    totalDays = 19
                ),
                vm.uiState.value.activeSyncState
            )

            batchGates[0].complete(Unit)
            advanceUntilIdle()
            assertEquals(
                ActiveSyncState(
                    trigger = SyncTrigger.BACKFILL,
                    webhookId = "wh-1",
                    currentBatch = 2,
                    totalBatches = 3,
                    daysDelivered = 7,
                    totalDays = 19
                ),
                vm.uiState.value.activeSyncState
            )

            batchGates[1].complete(Unit)
            advanceUntilIdle()
            assertEquals(
                ActiveSyncState(
                    trigger = SyncTrigger.BACKFILL,
                    webhookId = "wh-1",
                    currentBatch = 3,
                    totalBatches = 3,
                    daysDelivered = 14,
                    totalDays = 19
                ),
                vm.uiState.value.activeSyncState
            )

            batchGates[2].complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isAnySyncActive)
            assertEquals(3, sender.postedUrls.size)
            assertEquals(1, usageSource.probeCalls)
            assertEquals(listOf(LocalDate.of(2026, 11, 25)), usageSource.requestedEarliestEventDates)
            assertEquals(
                "Delivered 19 day(s) across 3 batches (HTTP 200).",
                vm.uiState.value.snackbarMessage
            )
        }

    @Test
    fun `prepareBackfill computes exact gap-aware counts from observed date sets and reuses fresh probe only within TTL`() =
        runTest(testDispatcher) {
            val zone = ZoneId.of("UTC")
            var currentNowMs = LocalDate.of(2026, 11, 30)
                .atTime(15, 0)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            val endpoint = WebhookEndpoint(
                id = "wh-1",
                name = "Analytics",
                url = "https://hooks.example.com/usage",
                enabled = true
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(endpoint)
                )
            )
            val usageSource = FakeUsageDataSource(
                probeResult = RetentionProbeResult.Success(
                    earliestRetainedDate = LocalDate.of(2026, 11, 10),
                    earliestEventDate = LocalDate.of(2026, 11, 25),
                    earliestDailyStatsDate = LocalDate.of(2026, 11, 10),
                    observedEventDates = setOf(
                        LocalDate.of(2026, 11, 25),
                        LocalDate.of(2026, 11, 27),
                        LocalDate.of(2026, 11, 30) // today: excluded from pastDaysCount
                    ),
                    observedDailyStatsDates = setOf(
                        LocalDate.of(2026, 11, 10), // summary-only
                        LocalDate.of(2026, 11, 15), // summary-only (with gaps Nov 11..14, Nov 16..24)
                        LocalDate.of(2026, 11, 25), // overlapped with events -> not summary-only
                        LocalDate.of(2026, 11, 28)  // summary-only gap after earliestEventDate
                    )
                )
            )
            val sender = FakeWebhookSender()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { currentNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher,
                clockMs = { currentNowMs },
                zoneProvider = { zone }
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            vm.prepareBackfill("wh-1")
            advanceUntilIdle()

            val ready = vm.uiState.value.backfillProbeState as BackfillProbeUiState.Ready
            assertEquals(1, usageSource.probeCalls)
            assertEquals(5, ready.pastDaysCount) // Nov 10, 15, 25, 27, 28
            assertEquals(3, ready.summaryOnlyDaysCount) // Nov 10, 15, 28
            assertEquals(LocalDate.of(2026, 11, 10), ready.earliestRetainedDate)
            assertEquals(LocalDate.of(2026, 11, 28), ready.rangeEndDate)

            // Confirm within TTL (30s later): reuses cached probe -> no second probe call
            currentNowMs += 30_000L
            vm.backfillWebhook("wh-1")
            advanceUntilIdle()
            assertEquals(1, usageSource.probeCalls)
            assertEquals(listOf(LocalDate.of(2026, 11, 25)), usageSource.requestedEarliestEventDates)

            // Prepare again and let TTL expire (61s later) -> SyncCoordinator probes again
            vm.prepareBackfill("wh-1")
            advanceUntilIdle()
            assertEquals(2, usageSource.probeCalls)

            currentNowMs += WebhooksViewModel.PROBE_CACHE_TTL_MS + 1_000L
            vm.backfillWebhook("wh-1")
            advanceUntilIdle()
            assertEquals(3, usageSource.probeCalls)
        }

    @Test
    fun `deleteWebhook dismisses open backfill prompt targeting the deleted webhook`() =
        runTest(testDispatcher) {
            val endpoint1 = WebhookEndpoint(
                id = "wh-1",
                name = "One",
                url = "https://one.example.com/hook",
                enabled = true
            )
            val endpoint2 = WebhookEndpoint(
                id = "wh-2",
                name = "Two",
                url = "https://two.example.com/hook",
                enabled = true
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(endpoint1, endpoint2)
                )
            )
            val usageSource = FakeUsageDataSource()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = FakeWebhookSender(),
                json = json
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            vm.prepareBackfill("wh-1")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.backfillProbeState is BackfillProbeUiState.Ready)

            // Deleting a different webhook preserves wh-1's open prompt
            vm.deleteWebhook("wh-2")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.backfillProbeState is BackfillProbeUiState.Ready)

            // Deleting wh-1 dismisses the open prompt immediately
            vm.deleteWebhook("wh-1")
            advanceUntilIdle()
            assertEquals(BackfillProbeUiState.Idle, vm.uiState.value.backfillProbeState)
        }

    @Test
    fun `formatDateRange includes year when spanning years or outside referenceYear`() {
        assertEquals(
            "Nov 12 – Nov 29",
            me.azraftaohid.usagehook.ui.formatDateRange(
                start = LocalDate.of(2026, 11, 12),
                end = LocalDate.of(2026, 11, 29),
                locale = java.util.Locale.US,
                referenceYear = 2026
            )
        )
        assertEquals(
            "Dec 28, 2025 – Jan 3, 2026",
            me.azraftaohid.usagehook.ui.formatDateRange(
                start = LocalDate.of(2025, 12, 28),
                end = LocalDate.of(2026, 1, 3),
                locale = java.util.Locale.US,
                referenceYear = 2026
            )
        )
        assertEquals(
            "Dec 20, 2025 – Dec 31, 2025",
            me.azraftaohid.usagehook.ui.formatDateRange(
                start = LocalDate.of(2025, 12, 20),
                end = LocalDate.of(2025, 12, 31),
                locale = java.util.Locale.US,
                referenceYear = 2026
            )
        )
    }

    @Test
    fun `formatShortIsoDate formats same-year and cross-year ISO dates`() {
        assertEquals(
            "Dec 1",
            me.azraftaohid.usagehook.ui.formatShortIsoDate(
                isoDate = "2026-12-01",
                locale = java.util.Locale.US,
                referenceYear = 2026
            )
        )
        assertEquals(
            "Dec 1, 2025",
            me.azraftaohid.usagehook.ui.formatShortIsoDate(
                isoDate = "2025-12-01",
                locale = java.util.Locale.US,
                referenceYear = 2026
            )
        )
        assertEquals(
            "not-a-date",
            me.azraftaohid.usagehook.ui.formatShortIsoDate(
                isoDate = "not-a-date",
                locale = java.util.Locale.US,
                referenceYear = 2026
            )
        )
    }

    @Test
    fun `enabledWebhooksCount and canSyncAll reflect permission, corruption, enabled endpoints, and active sync`() =
        runTest(testDispatcher) {
            val enabledEndpoint = WebhookEndpoint(
                id = "wh-1",
                name = "Primary",
                url = "https://one.example.com/hook",
                enabled = true
            )
            val disabledEndpoint = WebhookEndpoint(
                id = "wh-2",
                name = "Secondary",
                url = "https://two.example.com/hook",
                enabled = false
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(enabledEndpoint, disabledEndpoint),
                    credentialsCorrupted = true
                )
            )
            val sender = FakeWebhookSender()
            val usageSource = FakeUsageDataSource()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            var permission = false
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { permission },
                ioDispatcher = testDispatcher,
                zoneProvider = { ZoneId.of("UTC") }
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            // Permission missing + credentials corrupted -> canSyncAll false
            assertEquals(1, vm.uiState.value.enabledWebhooksCount)
            assertFalse(vm.uiState.value.canSyncAll)

            // Grant permission, still corrupted -> canSyncAll false
            permission = true
            vm.refreshPermission()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.canSyncAll)

            // Clear corruption and add two webhooks (one disabled)
            vm.resetCorruptedCredentials()
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.enabledWebhooksCount)
            assertFalse(vm.uiState.value.canSyncAll)

            vm.saveWebhook(
                name = "Paused",
                url = "https://paused.example.com/hook",
                headers = emptyList(),
                enabled = false
            )
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.enabledWebhooksCount)
            assertFalse(vm.uiState.value.canSyncAll)

            vm.saveWebhook(
                name = "Active",
                url = "https://active.example.com/hook",
                headers = emptyList(),
                enabled = true
            )
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.enabledWebhooksCount)
            assertTrue(vm.uiState.value.canSyncAll)

            // While sync is active -> canSyncAll false
            val activeId = store.snapshot().webhooks.first { it.enabled }.id
            sender.blockGate = CompletableDeferred()
            vm.testWebhook(activeId)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isAnySyncActive)
            assertFalse(vm.uiState.value.canSyncAll)

            sender.blockGate?.complete(Unit)
            sender.blockGate = null
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isAnySyncActive)
            assertTrue(vm.uiState.value.canSyncAll)
        }

    @Test
    fun `syncAllNow syncs all enabled webhooks, exposes isSyncingAll while running, and shows summary snackbar`() =
        runTest(testDispatcher) {
            val zone = ZoneId.of("UTC")
            val fixedNowMs = LocalDate.of(2026, 11, 30)
                .atTime(15, 0)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(
                        WebhookEndpoint(
                            id = "wh-1",
                            name = "One",
                            url = "https://one.example.com/hook",
                            enabled = true
                        ),
                        WebhookEndpoint(
                            id = "wh-2",
                            name = "Two",
                            url = "https://two.example.com/hook",
                            enabled = true
                        ),
                        WebhookEndpoint(
                            id = "wh-3",
                            name = "Paused",
                            url = "https://paused.example.com/hook",
                            enabled = false
                        )
                    )
                )
            )
            val sender = FakeWebhookSender()
            val usageSource = FakeUsageDataSource()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher,
                clockMs = { fixedNowMs },
                zoneProvider = { zone }
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()
            assertEquals(2, vm.uiState.value.enabledWebhooksCount)
            assertTrue(vm.uiState.value.canSyncAll)

            sender.blockGate = CompletableDeferred()
            vm.syncAllNow()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isAnySyncActive)
            assertTrue(vm.uiState.value.isSyncingAll)
            assertNull(vm.uiState.value.syncingWebhookId)
            assertFalse(vm.uiState.value.canSyncAll)

            sender.blockGate?.complete(Unit)
            sender.blockGate = null
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isAnySyncActive)
            assertFalse(vm.uiState.value.isSyncingAll)
            assertTrue(vm.uiState.value.canSyncAll)
            assertEquals(
                listOf("https://one.example.com/hook", "https://two.example.com/hook"),
                sender.postedUrls
            )
            assertEquals("Synced 2/2 webhooks.", vm.uiState.value.snackbarMessage)
        }

    @Test
    fun `syncAllNow reports partial failures in summary snackbar`() =
        runTest(testDispatcher) {
            val zone = ZoneId.of("UTC")
            val fixedNowMs = LocalDate.of(2026, 11, 30)
                .atTime(15, 0)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(
                        WebhookEndpoint(
                            id = "wh-1",
                            name = "One",
                            url = "https://one.example.com/hook",
                            enabled = true
                        ),
                        WebhookEndpoint(
                            id = "wh-2",
                            name = "Two",
                            url = "https://two.example.com/hook",
                            enabled = true
                        )
                    )
                )
            )
            val sender = FakeWebhookSender().apply {
                responseForUrl = { url ->
                    if (url.contains("two.example.com")) {
                        WebhookDeliveryResult.PermanentFailure(
                            httpCode = 404,
                            durationMs = 15L,
                            summary = "Not found"
                        )
                    } else {
                        WebhookDeliveryResult.Success(httpCode = 200, durationMs = 25L)
                    }
                }
            }
            val usageSource = FakeUsageDataSource()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher,
                clockMs = { fixedNowMs },
                zoneProvider = { zone }
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            vm.syncAllNow()
            advanceUntilIdle()

            assertEquals("Synced 1/2 webhooks (1 failed).", vm.uiState.value.snackbarMessage)
        }
}
