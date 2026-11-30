package me.azraftaohid.usagehook.ui.logs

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
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.WebhookEndpoint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class LogsViewModelTest {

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

        override suspend fun deleteWebhook(webhookId: String) {
            state.value = state.value.copy(
                webhooks = state.value.webhooks.filterNot { it.id == webhookId }
            )
        }

        override suspend fun resetAllWatermarks() = Unit

        override suspend fun recordWebhookDelivery(
            webhookId: String?,
            entry: DeliveryLogEntry,
            newLastFinalizedDate: String?,
            syncedAtMs: Long?
        ) = Unit

        override suspend fun clearDeliveryLogs() {
            state.value = state.value.copy(deliveryLogs = emptyList())
        }

        override suspend fun resetCorruptedCredentials() = Unit
        override suspend fun setDeviceLabel(label: String) = Unit
        override suspend fun setAutoSyncEnabled(enabled: Boolean) = Unit
        override suspend fun setSyncInterval(interval: SyncInterval) = Unit
        override suspend fun setWifiOnly(enabled: Boolean) = Unit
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
    fun `filters by outcome and webhook, resets deleted webhook filter, and clears logs`() =
        runTest(testDispatcher) {
            val logs = listOf(
                DeliveryLogEntry(
                    id = "1",
                    timestampMs = 4_000L,
                    webhookId = "w1",
                    webhookName = "Home",
                    targetDates = listOf("2026-11-30"),
                    trigger = SyncTrigger.AUTO,
                    outcome = DeliveryOutcome.SUCCESS,
                    httpCode = 200,
                    daysSent = 1,
                    message = "Delivered 1 day(s) (HTTP 200)."
                ),
                DeliveryLogEntry(
                    id = "2",
                    timestampMs = 3_000L,
                    webhookId = "w1",
                    webhookName = "Home",
                    targetDates = listOf("2026-11-30"),
                    trigger = SyncTrigger.MANUAL,
                    outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                    httpCode = 503,
                    daysSent = 1,
                    message = "HTTP 503"
                ),
                DeliveryLogEntry(
                    id = "3",
                    timestampMs = 2_000L,
                    webhookId = "w2",
                    webhookName = "Work",
                    trigger = SyncTrigger.TEST,
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    httpCode = 401,
                    message = "HTTP 401"
                ),
                DeliveryLogEntry(
                    id = "4",
                    timestampMs = 1_000L,
                    webhookId = null,
                    webhookName = "All Webhooks",
                    trigger = SyncTrigger.AUTO,
                    outcome = DeliveryOutcome.USER_LOCKED,
                    message = "Device is locked; deferring usage read."
                )
            )
            val store = FakeSettingsStore(
                AppSettings(
                    webhooks = listOf(
                        WebhookEndpoint(id = "w1", name = "Home", url = "https://home.example.com"),
                        WebhookEndpoint(id = "w2", name = "Work", url = "https://work.example.com")
                    ),
                    deliveryLogs = logs
                )
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = LogsViewModel(
                settingsRepository = store,
                applicationScope = appScope
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.allLogsCount)
            assertEquals(4, vm.uiState.value.filteredLogs.size)
            assertFalse(vm.uiState.value.hasActiveFilters)

            vm.setWebhookFilter("w1")
            advanceUntilIdle()
            assertEquals(listOf("1", "2"), vm.uiState.value.filteredLogs.map { it.id })
            assertTrue(vm.uiState.value.hasActiveFilters)

            vm.setOutcomeFilter(DeliveryOutcome.RETRYABLE_FAILURE)
            advanceUntilIdle()
            assertEquals(listOf("2"), vm.uiState.value.filteredLogs.map { it.id })

            vm.setOutcomeFilter(DeliveryOutcome.USER_LOCKED)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.filteredLogs.isEmpty())

            // Deleting selected webhook automatically clears invalid webhook filter
            store.deleteWebhook("w1")
            advanceUntilIdle()
            assertNull(vm.uiState.value.selectedWebhookId)
            assertEquals(listOf("4"), vm.uiState.value.filteredLogs.map { it.id })

            vm.clearFilters()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.hasActiveFilters)
            assertEquals(4, vm.uiState.value.filteredLogs.size)

            vm.clearLogs()
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.allLogsCount)
            assertTrue(vm.uiState.value.filteredLogs.isEmpty())
            assertEquals("Delivery logs cleared.", vm.uiState.value.snackbarMessage)

            vm.consumeSnackbar()
            advanceUntilIdle()
            assertNull(vm.uiState.value.snackbarMessage)
        }
}
