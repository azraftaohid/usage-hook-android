package me.azraftaohid.usagehook.ui.home

import androidx.work.WorkInfo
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
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.WebhookEndpoint
import me.azraftaohid.usagehook.sync.ScheduleWorkSnapshot
import me.azraftaohid.usagehook.sync.SyncCoordinator
import me.azraftaohid.usagehook.sync.SyncScheduleController
import me.azraftaohid.usagehook.sync.WebhookDeliveryResult
import me.azraftaohid.usagehook.sync.WebhookSender
import me.azraftaohid.usagehook.ui.logs.LogPayloadLoadState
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
class HomeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeSettingsStore(
        initial: AppSettings,
        val payloadsById: MutableMap<String, String> = mutableMapOf()
    ) : SettingsStore {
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
        ): String = id ?: UUID.randomUUID().toString()

        override suspend fun setWebhookEnabled(webhookId: String, enabled: Boolean) = Unit
        override suspend fun deleteWebhook(webhookId: String) = Unit
        override suspend fun resetAllWatermarks() = Unit

        override suspend fun recordWebhookDelivery(
            webhookId: String?,
            entry: DeliveryLogEntry,
            newLastFinalizedDate: String?,
            syncedAtMs: Long?,
            sentPayloadJson: String?
        ) {
            val updatedLogs = (listOf(entry) + state.value.deliveryLogs)
                .take(SettingsRepository.MAX_LOG_ENTRIES)
            val updatedWebhooks = state.value.webhooks.map { webhook ->
                if (webhook.id == webhookId) {
                    webhook.copy(
                        lastFinalizedDate = newLastFinalizedDate ?: webhook.lastFinalizedDate,
                        lastSyncedAtMs = syncedAtMs ?: webhook.lastSyncedAtMs
                    )
                } else {
                    webhook
                }
            }
            state.value = state.value.copy(
                webhooks = updatedWebhooks,
                deliveryLogs = updatedLogs
            )
        }

        override suspend fun clearDeliveryLogs() {
            state.value = state.value.copy(deliveryLogs = emptyList())
        }

        override suspend fun readDeliveryPayload(entryId: String): String? = payloadsById[entryId]

        override suspend fun resetCorruptedCredentials() = Unit
        override suspend fun setDeviceLabel(label: String) = Unit
        override suspend fun setAutoSyncEnabled(enabled: Boolean) = Unit
        override suspend fun setScheduleMode(mode: SyncScheduleMode) = Unit
        override suspend fun setSyncIntervalMinutes(minutes: Long) = Unit
        override suspend fun setScheduledTimes(times: List<DailySyncTime>) = Unit
        override suspend fun upsertDailySyncTime(candidate: DailySyncTime, editingTarget: DailySyncTime?) = Unit
        override suspend fun removeDailySyncTime(target: DailySyncTime) = Unit
        override suspend fun setWifiOnly(enabled: Boolean) = Unit
        override suspend fun setRetainSentPayloads(enabled: Boolean) = Unit

        fun update(transform: (AppSettings) -> AppSettings) {
            state.value = transform(state.value)
        }
    }

    private class FakeSyncScheduleController : SyncScheduleController {
        val workSnapshotFlow = MutableStateFlow(ScheduleWorkSnapshot())
        override suspend fun syncSchedule(
            enabled: Boolean,
            scheduleConfig: SyncScheduleConfig,
            wifiOnly: Boolean
        ) = Unit
        override suspend fun chainNextDailySlotIfNeeded(settings: AppSettings) = Unit
        override suspend fun reconcileOnStartup(settings: AppSettings) = Unit
        override suspend fun rescheduleOnTimeChange(settings: AppSettings) = Unit
        override fun observeScheduleWork(): Flow<ScheduleWorkSnapshot> = workSnapshotFlow.asStateFlow()
    }

    private class FakeUsageDataSource : UsageDataSource {
        var recentReadsCount: Int = 0
        var nextRecentResult: UsageReadResult? = null
        var todayTotalMs: Long = 3_600_000L

        override fun probeEarliestRetainedDate(
            nowMs: Long,
            zoneId: ZoneId
        ): RetentionProbeResult = RetentionProbeResult.Success(LocalDate.of(2026, 11, 27))

        override fun readSnapshotsForDates(
            dates: List<LocalDate>,
            zoneId: ZoneId,
            nowMs: Long,
            earliestEventDate: LocalDate?
        ): UsageReadResult {
            val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            val snapshots = dates.mapIndexed { idx, date ->
                val isToday = !date.isBefore(today)
                val startMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val endMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val fgMs = if (isToday) todayTotalMs else (idx + 1) * 900_000L
                DailyUsageSnapshot(
                    date = date.toString(),
                    timezone = zoneId.id,
                    windowStartMs = startMs,
                    windowEndMs = minOf(endMs, nowMs),
                    isFinal = !isToday,
                    totalScreenOnMs = fgMs + 300_000L,
                    totalAppForegroundMs = fgMs,
                    screenOnCount = 12,
                    unlockCount = 8,
                    hadObservedData = true,
                    apps = listOf(
                        AppUsageSummary(
                            packageName = "com.example.browser",
                            appName = "Browser",
                            foregroundMs = fgMs,
                            launchCount = 4,
                            lastUsedMs = startMs + 60_000L,
                            isLaunchable = true
                        )
                    )
                )
            }
            return UsageReadResult.Success(snapshots)
        }

        override fun readRecentSnapshots(
            maxDays: Int,
            zoneId: ZoneId,
            nowMs: Long
        ): UsageReadResult {
            recentReadsCount++
            nextRecentResult?.let { return it }
            return super.readRecentSnapshots(maxDays, zoneId, nowMs)
        }

        override fun readTodayTotalMs(zoneId: ZoneId, nowMs: Long): Long = todayTotalMs

        override fun readRawEventsForDebugExport(nowMs: Long): RawEventsExportResult =
            RawEventsExportResult.Success("{}", 0)
    }

    private class FakeWebhookSender : WebhookSender {
        var blockGate: CompletableDeferred<Unit>? = null
        val postedUrls = mutableListOf<String>()

        override suspend fun postJson(
            url: String,
            deliveryId: String,
            customHeaders: List<CustomHeader>,
            jsonBody: String,
            allConfiguredUrls: Collection<String>
        ): WebhookDeliveryResult {
            blockGate?.await()
            postedUrls.add(url)
            return WebhookDeliveryResult.Success(httpCode = 200, durationMs = 30L)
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
    fun `refresh loads recent snapshots when permission granted and clears when missing`() =
        runTest(testDispatcher) {
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    autoSyncEnabled = true,
                    scheduleConfig = SyncScheduleConfig(intervalMinutes = 180L),
                    wifiOnly = true,
                    webhooks = listOf(
                        WebhookEndpoint(
                            id = "w1",
                            name = "Primary",
                            url = "https://example.com/hook",
                            enabled = true
                        ),
                        WebhookEndpoint(
                            id = "w2",
                            name = "Paused",
                            url = "https://example.com/hook2",
                            enabled = false
                        )
                    )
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
            var permissionGranted = false

            val vm = HomeViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                syncScheduler = FakeSyncScheduleController(),
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { permissionGranted },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            assertFalse(vm.uiState.value.hasUsagePermission)
            assertFalse(vm.uiState.value.canSyncAll)
            assertTrue(vm.uiState.value.recentSnapshots.isEmpty())
            assertNull(vm.uiState.value.todaySnapshot)
            assertEquals(0, usageSource.recentReadsCount)

            permissionGranted = true
            vm.refresh()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.hasUsagePermission)
            assertTrue(state.canSyncAll)
            assertEquals(1, state.enabledWebhooksCount)
            assertEquals(2, state.totalWebhooksCount)
            assertEquals(7, state.recentSnapshots.size)
            assertNotNull(state.todaySnapshot)
            assertEquals(3_600_000L, state.todaySnapshot?.totalAppForegroundMs)
            assertEquals(1, usageSource.recentReadsCount)

            // UserLocked state surfaces cleanly
            usageSource.nextRecentResult = UsageReadResult.UserLocked
            vm.refresh()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isUserLocked)
        }

    @Test
    fun `syncAllNow executes manual sync in applicationScope and refreshes usage afterwards`() =
        runTest(testDispatcher) {
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    webhooks = listOf(
                        WebhookEndpoint(
                            id = "w1",
                            name = "Primary",
                            url = "https://one.example.com/hook",
                            enabled = true
                        ),
                        WebhookEndpoint(
                            id = "w2",
                            name = "Secondary",
                            url = "https://two.example.com/hook",
                            enabled = true
                        )
                    )
                )
            )
            val usageSource = FakeUsageDataSource()
            val sender = FakeWebhookSender()
            val fixedNowMs = LocalDate.of(2026, 11, 30)
                .atTime(18, 0)
                .atZone(ZoneId.of("UTC"))
                .toInstant()
                .toEpochMilli()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = sender,
                json = json,
                clockMs = { fixedNowMs }
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))

            val vm = HomeViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                syncScheduler = FakeSyncScheduleController(),
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()
            assertEquals(1, usageSource.recentReadsCount)

            sender.blockGate = CompletableDeferred()
            usageSource.todayTotalMs = 5_400_000L
            vm.syncAllNow()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.isAnySyncActive)
            assertFalse(vm.uiState.value.canSyncAll)

            sender.blockGate?.complete(Unit)
            sender.blockGate = null
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.isAnySyncActive)
            assertEquals(2, sender.postedUrls.size)
            assertEquals("Synced 2/2 webhooks.", state.snackbarMessage)
            assertEquals(2, state.recentDeliveries.size)
            assertEquals(DeliveryOutcome.SUCCESS, state.recentDeliveries.first().outcome)
            assertEquals(2, usageSource.recentReadsCount)
            assertEquals(5_400_000L, state.todaySnapshot?.totalAppForegroundMs)

            vm.consumeSnackbar()
            advanceUntilIdle()
            assertNull(vm.uiState.value.snackbarMessage)
        }

    @Test
    fun `openLog and dismissLogDetail manage delivery detail sheet state from Home`() =
        runTest(testDispatcher) {
            val retainedEntry = DeliveryLogEntry(
                id = "home-log-1",
                timestampMs = 5_000L,
                webhookId = "w1",
                webhookName = "Primary",
                trigger = SyncTrigger.MANUAL,
                outcome = DeliveryOutcome.SUCCESS,
                httpCode = 200,
                hasPayload = true,
                payloadBytes = 30
            )
            val missingEntry = DeliveryLogEntry(
                id = "home-log-missing",
                timestampMs = 4_000L,
                webhookId = "w1",
                webhookName = "Primary",
                trigger = SyncTrigger.MANUAL,
                outcome = DeliveryOutcome.SUCCESS,
                httpCode = 200,
                hasPayload = true,
                payloadBytes = 30
            )
            val noPayloadEntry = DeliveryLogEntry(
                id = "home-log-none",
                timestampMs = 3_000L,
                webhookId = null,
                webhookName = "All Webhooks",
                trigger = SyncTrigger.AUTO,
                outcome = DeliveryOutcome.USER_LOCKED,
                hasPayload = false
            )

            val rawJson = """{"syncId":"home-log-1","test":true}"""
            val store = FakeSettingsStore(
                initial = AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    deliveryLogs = listOf(retainedEntry, missingEntry, noPayloadEntry)
                ),
                payloadsById = mutableMapOf("home-log-1" to rawJson)
            )
            val usageSource = FakeUsageDataSource()
            val coordinator = SyncCoordinator(
                settingsRepository = store,
                usageStatsReader = usageSource,
                webhookClient = FakeWebhookSender(),
                json = json
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = HomeViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                syncScheduler = FakeSyncScheduleController(),
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher,
                computeDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            vm.openLog(retainedEntry)
            advanceUntilIdle()
            assertEquals(retainedEntry, vm.uiState.value.selectedLogEntry)
            val loaded = vm.uiState.value.selectedLogPayloadState as LogPayloadLoadState.Loaded
            assertEquals(rawJson, loaded.rawJson)
            assertTrue(loaded.prettyJson.contains("\"syncId\": \"home-log-1\""))

            vm.openLog(noPayloadEntry)
            advanceUntilIdle()
            assertEquals(LogPayloadLoadState.NotRetained, vm.uiState.value.selectedLogPayloadState)

            vm.openLog(missingEntry)
            advanceUntilIdle()
            assertEquals(LogPayloadLoadState.Unavailable, vm.uiState.value.selectedLogPayloadState)

            vm.dismissLogDetail()
            advanceUntilIdle()
            assertNull(vm.uiState.value.selectedLogEntry)
            assertEquals(LogPayloadLoadState.Idle, vm.uiState.value.selectedLogPayloadState)
        }

    @Test
    fun `scheduleConfig and nextScheduledAtMs react across INTERVAL, DAILY_TIMES, empty times, and paused`() =
        runTest(testDispatcher) {
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel",
                    autoSyncEnabled = true,
                    scheduleConfig = SyncScheduleConfig(
                        mode = SyncScheduleMode.INTERVAL,
                        intervalMinutes = 40L
                    )
                )
            )
            val scheduler = FakeSyncScheduleController()
            val periodicMs = 1_750_000_100_000L
            val dailyMs = 1_750_000_200_000L
            scheduler.workSnapshotFlow.value = ScheduleWorkSnapshot(
                periodicWorkInfo = WorkInfo(
                    id = UUID.randomUUID(),
                    state = WorkInfo.State.ENQUEUED,
                    tags = emptySet(),
                    nextScheduleTimeMillis = periodicMs
                ),
                dailyWorkInfo = WorkInfo(
                    id = UUID.randomUUID(),
                    state = WorkInfo.State.ENQUEUED,
                    tags = emptySet(),
                    nextScheduleTimeMillis = dailyMs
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
            val vm = HomeViewModel(
                settingsRepository = store,
                syncCoordinator = coordinator,
                syncScheduler = scheduler,
                usageStatsReader = usageSource,
                applicationScope = appScope,
                permissionChecker = { true },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            // INTERVAL active -> exposes periodicWorkInfo nextScheduledAtMs
            assertEquals(SyncScheduleMode.INTERVAL, vm.uiState.value.scheduleConfig.mode)
            assertEquals(40L, vm.uiState.value.scheduleConfig.intervalMinutes)
            assertFalse(vm.uiState.value.hasNoScheduledTimes)
            assertEquals(periodicMs, vm.uiState.value.nextScheduledAtMs)

            // DAILY_TIMES empty -> hasNoScheduledTimes = true and nextScheduledAtMs = null
            store.update {
                it.copy(
                    scheduleConfig = SyncScheduleConfig(
                        mode = SyncScheduleMode.DAILY_TIMES,
                        intervalMinutes = 40L,
                        scheduledTimes = emptyList()
                    )
                )
            }
            advanceUntilIdle()
            assertTrue(vm.uiState.value.hasNoScheduledTimes)
            assertNull(vm.uiState.value.nextScheduledAtMs)

            // DAILY_TIMES populated -> exposes dailyWorkInfo nextScheduledAtMs (not periodicMs)
            store.update {
                it.copy(
                    scheduleConfig = it.scheduleConfig.copy(
                        scheduledTimes = listOf(DailySyncTime(10, 0), DailySyncTime(16, 0))
                    )
                )
            }
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasNoScheduledTimes)
            assertEquals(dailyMs, vm.uiState.value.nextScheduledAtMs)

            // Paused -> nextScheduledAtMs = null
            store.update { it.copy(autoSyncEnabled = false) }
            advanceUntilIdle()
            assertFalse(vm.uiState.value.autoSyncEnabled)
            assertNull(vm.uiState.value.nextScheduledAtMs)
        }
}
