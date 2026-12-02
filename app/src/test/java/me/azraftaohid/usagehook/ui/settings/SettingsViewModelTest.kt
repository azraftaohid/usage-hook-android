package me.azraftaohid.usagehook.ui.settings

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
import me.azraftaohid.usagehook.sync.DailyTimeValidationResult
import me.azraftaohid.usagehook.sync.IntervalValidationResult
import me.azraftaohid.usagehook.sync.ScheduleWorkSnapshot
import me.azraftaohid.usagehook.sync.SyncScheduleController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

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
        ): String = id ?: UUID.randomUUID().toString()

        override suspend fun setWebhookEnabled(webhookId: String, enabled: Boolean) = Unit
        override suspend fun deleteWebhook(webhookId: String) = Unit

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
            state.value = state.value.copy(
                deliveryLogs = (listOf(entry) + state.value.deliveryLogs)
                    .take(SettingsRepository.MAX_LOG_ENTRIES)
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
            state.value = state.value.copy(deviceLabel = label.trim().ifBlank { "Android Device" })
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
            setScheduledTimes(
                SyncScheduleConfig.normalizeDailyTimes(updated)
                    .take(SyncScheduleConfig.MAX_DAILY_SYNC_TIMES)
            )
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

    private data class ScheduleCall(
        val enabled: Boolean,
        val scheduleConfig: SyncScheduleConfig,
        val wifiOnly: Boolean
    )

    private class FakeSyncScheduleController : SyncScheduleController {
        val calls = mutableListOf<ScheduleCall>()
        val workSnapshotFlow = MutableStateFlow(ScheduleWorkSnapshot())
        var onSyncSchedule: (suspend (ScheduleCall) -> Unit)? = null

        override suspend fun syncSchedule(
            enabled: Boolean,
            scheduleConfig: SyncScheduleConfig,
            wifiOnly: Boolean
        ) {
            val call = ScheduleCall(
                enabled = enabled,
                scheduleConfig = scheduleConfig,
                wifiOnly = wifiOnly
            )
            onSyncSchedule?.invoke(call)
            calls.add(call)
        }

        override suspend fun chainNextDailySlotIfNeeded(settings: AppSettings) = Unit
        override suspend fun reconcileOnStartup(settings: AppSettings) = Unit
        override suspend fun rescheduleOnTimeChange(settings: AppSettings) = Unit

        override fun observeScheduleWork(): Flow<ScheduleWorkSnapshot> = workSnapshotFlow.asStateFlow()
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
    fun `schedule controls persist settings and update WorkManager schedule`() =
        runTest(testDispatcher) {
            val initialConfig = SyncScheduleConfig(
                mode = SyncScheduleMode.INTERVAL,
                intervalMinutes = 60L
            )
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel 9",
                    autoSyncEnabled = false,
                    scheduleConfig = initialConfig,
                    wifiOnly = false
                )
            )
            val scheduler = FakeSyncScheduleController()
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = SettingsViewModel(
                settingsRepository = store,
                syncScheduler = scheduler,
                applicationScope = appScope,
                permissionChecker = { true },
                defaultLauncherPackageProvider = { "com.google.android.apps.nexuslauncher" },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            vm.setAutoSyncEnabled(true)
            advanceUntilIdle()
            assertTrue(store.snapshot().autoSyncEnabled)
            assertEquals(
                ScheduleCall(enabled = true, scheduleConfig = initialConfig, wifiOnly = false),
                scheduler.calls.last()
            )
            assertEquals("Automatic sync enabled.", vm.uiState.value.snackbarMessage)

            val sixHourConfig = initialConfig.copy(intervalMinutes = 360L)
            vm.setSyncIntervalMinutes(360L)
            advanceUntilIdle()
            assertEquals(360L, store.snapshot().scheduleConfig.intervalMinutes)
            assertEquals(
                ScheduleCall(enabled = true, scheduleConfig = sixHourConfig, wifiOnly = false),
                scheduler.calls.last()
            )

            vm.setWifiOnly(true)
            advanceUntilIdle()
            assertTrue(store.snapshot().wifiOnly)
            assertEquals(
                ScheduleCall(enabled = true, scheduleConfig = sixHourConfig, wifiOnly = true),
                scheduler.calls.last()
            )

            vm.setAutoSyncEnabled(false)
            advanceUntilIdle()
            assertFalse(store.snapshot().autoSyncEnabled)
            assertEquals(
                ScheduleCall(enabled = false, scheduleConfig = sixHourConfig, wifiOnly = true),
                scheduler.calls.last()
            )
        }

    @Test
    fun `maintenance actions, device label, and runtime state refresh work properly`() =
        runTest(testDispatcher) {
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel 9",
                    credentialsCorrupted = true,
                    webhooks = listOf(
                        WebhookEndpoint(
                            id = "w1",
                            name = "One",
                            url = "https://one.example.com/hook",
                            enabled = true,
                            lastFinalizedDate = "2026-11-29"
                        ),
                        WebhookEndpoint(
                            id = "w2",
                            name = "Two",
                            url = "https://two.example.com/hook",
                            enabled = false,
                            lastFinalizedDate = null
                        )
                    ),
                    deliveryLogs = listOf(
                        DeliveryLogEntry(
                            id = "log-1",
                            timestampMs = 1_000L,
                            webhookId = "w1",
                            webhookName = "One",
                            trigger = SyncTrigger.MANUAL,
                            outcome = DeliveryOutcome.SUCCESS
                        )
                    )
                )
            )
            val scheduler = FakeSyncScheduleController()
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            var permission = false
            var launcher: String? = null

            val vm = SettingsViewModel(
                settingsRepository = store,
                syncScheduler = scheduler,
                applicationScope = appScope,
                permissionChecker = { permission },
                defaultLauncherPackageProvider = { launcher },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            assertFalse(vm.uiState.value.hasUsagePermission)
            assertNull(vm.uiState.value.defaultLauncherPackage)
            assertEquals(1, vm.uiState.value.enabledWebhooksCount)
            assertEquals(2, vm.uiState.value.totalWebhooksCount)
            assertTrue(vm.uiState.value.hasAnyWatermark)
            assertEquals(1, vm.uiState.value.deliveryLogsCount)
            assertTrue(vm.uiState.value.credentialsCorrupted)

            permission = true
            launcher = "com.android.launcher3"
            vm.refreshRuntimeState()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.hasUsagePermission)
            assertEquals("com.android.launcher3", vm.uiState.value.defaultLauncherPackage)

            vm.saveDeviceLabel("  Work Phone  ")
            advanceUntilIdle()
            assertEquals("Work Phone", vm.uiState.value.deviceLabel)

            vm.resetAllWatermarks()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasAnyWatermark)
            assertTrue(store.snapshot().webhooks.all { it.lastFinalizedDate == null })

            vm.clearDeliveryLogs()
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.deliveryLogsCount)

            vm.resetCorruptedCredentials()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.credentialsCorrupted)

            // Payload retention defaults to true and toggles cleanly in applicationScope
            assertTrue(vm.uiState.value.retainSentPayloads)
            vm.setRetainSentPayloads(false)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.retainSentPayloads)
            assertFalse(store.snapshot().retainSentPayloads)

            vm.setRetainSentPayloads(true)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.retainSentPayloads)
            assertTrue(store.snapshot().retainSentPayloads)
        }

    @Test
    fun `custom intervals, mode switching, and daily times CRUD validate and sync cleanly`() =
        runTest(testDispatcher) {
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel 9",
                    autoSyncEnabled = true,
                    scheduleConfig = SyncScheduleConfig(
                        mode = SyncScheduleMode.INTERVAL,
                        intervalMinutes = 60L
                    ),
                    wifiOnly = false
                )
            )
            val scheduler = FakeSyncScheduleController()
            val enqueuedWork = WorkInfo(
                id = UUID.randomUUID(),
                state = WorkInfo.State.ENQUEUED,
                tags = emptySet(),
                nextScheduleTimeMillis = 1_750_000_000_000L
            )
            scheduler.workSnapshotFlow.value = ScheduleWorkSnapshot(
                periodicWorkInfo = enqueuedWork,
                dailyWorkInfo = enqueuedWork
            )

            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = SettingsViewModel(
                settingsRepository = store,
                syncScheduler = scheduler,
                applicationScope = appScope,
                permissionChecker = { true },
                defaultLauncherPackageProvider = { null },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            // Initial INTERVAL mode exposes nextScheduledAtMs
            assertEquals(1_750_000_000_000L, vm.uiState.value.nextScheduledAtMs)
            assertFalse(vm.uiState.value.hasNoScheduledTimes)

            // Reject out-of-range custom intervals without touching store or scheduler
            assertEquals(IntervalValidationResult.TooShort, vm.setSyncIntervalMinutes(10L))
            assertEquals(IntervalValidationResult.TooLong, vm.setSyncIntervalMinutes(1500L))
            advanceUntilIdle()
            assertEquals(60L, store.snapshot().scheduleConfig.intervalMinutes)
            assertTrue(scheduler.calls.isEmpty())

            // Accept valid custom intervals (40m, then 280m)
            assertEquals(IntervalValidationResult.Valid(40L), vm.setSyncIntervalMinutes(40L))
            advanceUntilIdle()
            assertEquals(40L, store.snapshot().scheduleConfig.intervalMinutes)
            assertEquals(40L, scheduler.calls.last().scheduleConfig.intervalMinutes)

            assertEquals(IntervalValidationResult.Valid(280L), vm.setSyncIntervalMinutes(280L))
            advanceUntilIdle()
            assertEquals(280L, store.snapshot().scheduleConfig.intervalMinutes)
            assertEquals(280L, scheduler.calls.last().scheduleConfig.intervalMinutes)

            // Switch to DAILY_TIMES with 0 times -> hasNoScheduledTimes clears nextScheduledAtMs
            vm.setScheduleMode(SyncScheduleMode.DAILY_TIMES)
            advanceUntilIdle()
            assertEquals(SyncScheduleMode.DAILY_TIMES, store.snapshot().scheduleConfig.mode)
            assertEquals(280L, store.snapshot().scheduleConfig.intervalMinutes)
            assertTrue(vm.uiState.value.hasNoScheduledTimes)
            assertNull(vm.uiState.value.nextScheduledAtMs)

            // Add daily times (out of order -> persisted sorted)
            assertEquals(DailyTimeValidationResult.Valid, vm.saveDailySyncTime(DailySyncTime(21, 0)))
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasNoScheduledTimes)
            assertEquals(1_750_000_000_000L, vm.uiState.value.nextScheduledAtMs)

            assertEquals(DailyTimeValidationResult.Valid, vm.saveDailySyncTime(DailySyncTime(9, 0)))
            advanceUntilIdle()
            assertEquals(
                listOf(DailySyncTime(9, 0), DailySyncTime(21, 0)),
                store.snapshot().scheduleConfig.scheduledTimes
            )

            // Reject duplicate and <15m gap
            assertEquals(
                DailyTimeValidationResult.Duplicate,
                vm.saveDailySyncTime(DailySyncTime(9, 0))
            )
            assertTrue(
                vm.saveDailySyncTime(DailySyncTime(9, 10)) is DailyTimeValidationResult.TooClose
            )

            // Edit existing slot in place
            assertEquals(
                DailyTimeValidationResult.Valid,
                vm.saveDailySyncTime(
                    candidate = DailySyncTime(9, 10),
                    editingTarget = DailySyncTime(9, 0)
                )
            )
            advanceUntilIdle()
            assertEquals(
                listOf(DailySyncTime(9, 10), DailySyncTime(21, 0)),
                store.snapshot().scheduleConfig.scheduledTimes
            )

            // Switching back to INTERVAL and back to DAILY_TIMES preserves both custom interval and times
            vm.setScheduleMode(SyncScheduleMode.INTERVAL)
            advanceUntilIdle()
            assertEquals(280L, store.snapshot().scheduleConfig.intervalMinutes)
            assertEquals(
                listOf(DailySyncTime(9, 10), DailySyncTime(21, 0)),
                store.snapshot().scheduleConfig.scheduledTimes
            )

            vm.setScheduleMode(SyncScheduleMode.DAILY_TIMES)
            advanceUntilIdle()
            assertEquals(SyncScheduleMode.DAILY_TIMES, scheduler.calls.last().scheduleConfig.mode)

            // Fill up to 12 slots and verify 13th is rejected
            val extraHours = listOf(0, 2, 4, 6, 8, 11, 13, 15, 17, 19)
            for (h in extraHours) {
                assertEquals(DailyTimeValidationResult.Valid, vm.saveDailySyncTime(DailySyncTime(h, 0)))
                advanceUntilIdle()
            }
            assertEquals(SyncScheduleConfig.MAX_DAILY_SYNC_TIMES, store.snapshot().scheduleConfig.scheduledTimes.size)
            assertEquals(
                DailyTimeValidationResult.MaxSlotsReached,
                vm.saveDailySyncTime(DailySyncTime(23, 0))
            )

            // Remove a daily time
            vm.removeDailySyncTime(DailySyncTime(21, 0))
            advanceUntilIdle()
            assertFalse(store.snapshot().scheduleConfig.scheduledTimes.contains(DailySyncTime(21, 0)))
            assertEquals(11, store.snapshot().scheduleConfig.scheduledTimes.size)
        }

    @Test
    fun `rapid sequential schedule mutations serialize cleanly and leave WorkManager synced with final state`() =
        runTest(testDispatcher) {
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel 9",
                    autoSyncEnabled = false,
                    scheduleConfig = SyncScheduleConfig(
                        mode = SyncScheduleMode.INTERVAL,
                        intervalMinutes = 60L,
                        scheduledTimes = listOf(DailySyncTime(8, 0), DailySyncTime(20, 0))
                    ),
                    wifiOnly = false
                )
            )
            val firstSyncGate = CompletableDeferred<Unit>()
            var callCount = 0
            val scheduler = FakeSyncScheduleController().apply {
                onSyncSchedule = {
                    if (callCount++ == 0) {
                        firstSyncGate.await()
                    }
                }
            }

            val appScope = CoroutineScope(StandardTestDispatcher(testScheduler))
            val vm = SettingsViewModel(
                settingsRepository = store,
                syncScheduler = scheduler,
                applicationScope = appScope,
                permissionChecker = { true },
                defaultLauncherPackageProvider = { null },
                ioDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            // Fire rapid back-to-back mutations while the first syncSchedule is suspended
            vm.setAutoSyncEnabled(true)
            vm.setSyncIntervalMinutes(180L)
            vm.setScheduleMode(SyncScheduleMode.DAILY_TIMES)
            vm.setWifiOnly(true)
            vm.removeDailySyncTime(DailySyncTime(8, 0))

            firstSyncGate.complete(Unit)
            advanceUntilIdle()

            val expectedFinalConfig = SyncScheduleConfig(
                mode = SyncScheduleMode.DAILY_TIMES,
                intervalMinutes = 180L,
                scheduledTimes = listOf(DailySyncTime(20, 0))
            )
            assertEquals(true, store.snapshot().autoSyncEnabled)
            assertEquals(true, store.snapshot().wifiOnly)
            assertEquals(expectedFinalConfig, store.snapshot().scheduleConfig)
            assertEquals(
                ScheduleCall(
                    enabled = true,
                    scheduleConfig = expectedFinalConfig,
                    wifiOnly = true
                ),
                scheduler.calls.last()
            )
        }
}
