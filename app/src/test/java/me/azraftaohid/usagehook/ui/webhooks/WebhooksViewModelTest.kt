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
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsRepository
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.data.WebhookEndpoint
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
            syncedAtMs: Long?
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

    private class FakeUsageDataSource(
        private val retainedEarliestDate: LocalDate? = LocalDate.of(2026, 11, 25)
    ) : UsageDataSource {
        override fun probeEarliestRetainedDate(
            nowMs: Long,
            zoneId: ZoneId
        ): RetentionProbeResult = RetentionProbeResult.Success(retainedEarliestDate)

        override fun readSnapshotsForDates(
            dates: List<LocalDate>,
            zoneId: ZoneId,
            nowMs: Long
        ): UsageReadResult {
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

        override suspend fun postJson(
            url: String,
            deliveryId: String,
            customHeaders: List<CustomHeader>,
            jsonBody: String,
            allConfiguredUrls: Collection<String>
        ): WebhookDeliveryResult {
            blockGate?.await()
            postedUrls.add(url)
            return WebhookDeliveryResult.Success(httpCode = 200, durationMs = 25L)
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
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = FakeUsageDataSource(),
                webhookClient = FakeWebhookSender(),
                json = json
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                applicationScope = appScope,
                permissionChecker = { true }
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
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = FakeUsageDataSource(),
                webhookClient = FakeWebhookSender(),
                json = json
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                applicationScope = appScope,
                permissionChecker = { true }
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
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = FakeUsageDataSource(LocalDate.of(2026, 11, 28)),
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            var permission = false
            val vm = WebhooksViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                applicationScope = appScope,
                permissionChecker = { permission }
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
        val coordinator = SyncCoordinator(
            settingsRepository = store,
            usageStatsReader = FakeUsageDataSource(),
            webhookClient = FakeWebhookSender(),
            json = json
        )
        val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val vm = WebhooksViewModel(
            settingsRepository = store,
            syncCoordinator = coordinator,
            applicationScope = appScope,
            permissionChecker = { true }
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
}
