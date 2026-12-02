package me.azraftaohid.usagehook.ui.settings

import androidx.work.WorkInfo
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
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsRepository
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.WebhookEndpoint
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

        override suspend fun setSyncInterval(interval: SyncInterval) {
            state.value = state.value.copy(syncInterval = interval)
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
        val interval: SyncInterval,
        val wifiOnly: Boolean
    )

    private class FakeSyncScheduleController : SyncScheduleController {
        val calls = mutableListOf<ScheduleCall>()
        private val workInfoFlow = MutableStateFlow<WorkInfo?>(null)

        override fun syncSchedule(enabled: Boolean, interval: SyncInterval, wifiOnly: Boolean) {
            calls.add(ScheduleCall(enabled = enabled, interval = interval, wifiOnly = wifiOnly))
        }

        override fun observeWorkInfo(): Flow<WorkInfo?> = workInfoFlow.asStateFlow()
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
            val store = FakeSettingsStore(
                AppSettings(
                    deviceId = "dev-1",
                    deviceLabel = "Pixel 9",
                    autoSyncEnabled = false,
                    syncInterval = SyncInterval.ONE_HOUR,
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
                ScheduleCall(enabled = true, interval = SyncInterval.ONE_HOUR, wifiOnly = false),
                scheduler.calls.last()
            )
            assertEquals("Automatic sync enabled.", vm.uiState.value.snackbarMessage)

            vm.setSyncInterval(SyncInterval.SIX_HOURS)
            advanceUntilIdle()
            assertEquals(SyncInterval.SIX_HOURS, store.snapshot().syncInterval)
            assertEquals(
                ScheduleCall(enabled = true, interval = SyncInterval.SIX_HOURS, wifiOnly = false),
                scheduler.calls.last()
            )

            vm.setWifiOnly(true)
            advanceUntilIdle()
            assertTrue(store.snapshot().wifiOnly)
            assertEquals(
                ScheduleCall(enabled = true, interval = SyncInterval.SIX_HOURS, wifiOnly = true),
                scheduler.calls.last()
            )

            vm.setAutoSyncEnabled(false)
            advanceUntilIdle()
            assertFalse(store.snapshot().autoSyncEnabled)
            assertEquals(
                ScheduleCall(enabled = false, interval = SyncInterval.SIX_HOURS, wifiOnly = true),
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
}
