package me.azraftaohid.usagehook.ui.logs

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
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.WebhookEndpoint
import me.azraftaohid.usagehook.ui.formatByteSize
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class LogsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeSettingsStore(
        initial: AppSettings,
        val payloadsById: MutableMap<String, String> = mutableMapOf()
    ) : SettingsStore {
        private val state = MutableStateFlow(initial)
        override val settingsFlow: Flow<AppSettings> = state.asStateFlow()
        val readGatesById = mutableMapOf<String, CompletableDeferred<Unit>>()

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
            syncedAtMs: Long?,
            sentPayloadJson: String?
        ) = Unit

        override suspend fun clearDeliveryLogs() {
            payloadsById.clear()
            state.value = state.value.copy(deliveryLogs = emptyList())
        }

        override suspend fun readDeliveryPayload(entryId: String): String? {
            readGatesById[entryId]?.await()
            return payloadsById[entryId]
        }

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

    @Test
    fun `openLog loads pretty-printed payload lazily, handles NotRetained and Unavailable, and cancels on switch or dismiss`() =
        runTest(testDispatcher) {
            val retainedEntry = DeliveryLogEntry(
                id = "log-retained",
                timestampMs = 4_000L,
                webhookId = "w1",
                webhookName = "Home",
                trigger = SyncTrigger.MANUAL,
                outcome = DeliveryOutcome.SUCCESS,
                httpCode = 200,
                hasPayload = true,
                payloadBytes = 42
            )
            val secondRetainedEntry = DeliveryLogEntry(
                id = "log-retained-2",
                timestampMs = 3_500L,
                webhookId = "w1",
                webhookName = "Home",
                trigger = SyncTrigger.MANUAL,
                outcome = DeliveryOutcome.SUCCESS,
                httpCode = 200,
                hasPayload = true,
                payloadBytes = 38
            )
            val missingFileEntry = DeliveryLogEntry(
                id = "log-missing",
                timestampMs = 3_000L,
                webhookId = "w1",
                webhookName = "Home",
                trigger = SyncTrigger.MANUAL,
                outcome = DeliveryOutcome.SUCCESS,
                httpCode = 200,
                hasPayload = true,
                payloadBytes = 20
            )
            val notRetainedEntry = DeliveryLogEntry(
                id = "log-none",
                timestampMs = 2_000L,
                webhookId = null,
                webhookName = "All Webhooks",
                trigger = SyncTrigger.AUTO,
                outcome = DeliveryOutcome.USER_LOCKED,
                hasPayload = false
            )

            val rawJson1 = """{"schemaVersion":1,"syncId":"log-retained","days":[]}"""
            val rawJson2 = """{"schemaVersion":1,"syncId":"log-retained-2","days":[]}"""
            val store = FakeSettingsStore(
                initial = AppSettings(
                    deliveryLogs = listOf(retainedEntry, secondRetainedEntry, missingFileEntry, notRetainedEntry)
                ),
                payloadsById = mutableMapOf(
                    "log-retained" to rawJson1,
                    "log-retained-2" to rawJson2
                )
            )
            val appScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val vm = LogsViewModel(
                settingsRepository = store,
                applicationScope = appScope,
                computeDispatcher = testDispatcher
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect {}
            }
            advanceUntilIdle()

            // 1. Opening a retained entry transitions Loading -> Loaded with rawJson + prettyJson
            val gate1 = CompletableDeferred<Unit>()
            store.readGatesById["log-retained"] = gate1
            vm.openLog(retainedEntry)
            advanceUntilIdle()
            assertEquals(retainedEntry, vm.uiState.value.selectedLogEntry)
            assertEquals(LogPayloadLoadState.Loading, vm.uiState.value.selectedLogPayloadState)

            gate1.complete(Unit)
            store.readGatesById.remove("log-retained")
            advanceUntilIdle()
            val loaded = vm.uiState.value.selectedLogPayloadState as LogPayloadLoadState.Loaded
            assertEquals(rawJson1, loaded.rawJson)
            assertTrue(loaded.prettyJson.contains("\n"))
            assertTrue(loaded.prettyJson.contains("\"syncId\": \"log-retained\""))
            assertTrue(loaded.lines.size > 1)

            // 2. Opening a log with hasPayload == false immediately reports NotRetained
            vm.openLog(notRetainedEntry)
            advanceUntilIdle()
            assertEquals(notRetainedEntry, vm.uiState.value.selectedLogEntry)
            assertEquals(LogPayloadLoadState.NotRetained, vm.uiState.value.selectedLogPayloadState)

            // 3. Opening a log with hasPayload == true but missing file reports Unavailable
            vm.openLog(missingFileEntry)
            advanceUntilIdle()
            assertEquals(missingFileEntry, vm.uiState.value.selectedLogEntry)
            assertEquals(LogPayloadLoadState.Unavailable, vm.uiState.value.selectedLogPayloadState)

            // 4. Switching from log A (in-flight) to log B cancels log A and never overwrites log B
            val gateA = CompletableDeferred<Unit>()
            store.readGatesById["log-retained"] = gateA
            vm.openLog(retainedEntry)
            advanceUntilIdle()
            assertEquals(LogPayloadLoadState.Loading, vm.uiState.value.selectedLogPayloadState)

            vm.openLog(secondRetainedEntry)
            advanceUntilIdle()
            val loadedB = vm.uiState.value.selectedLogPayloadState as LogPayloadLoadState.Loaded
            assertEquals(secondRetainedEntry, vm.uiState.value.selectedLogEntry)
            assertEquals(rawJson2, loadedB.rawJson)

            // Completing log A's gate afterward must not overwrite log B
            gateA.complete(Unit)
            store.readGatesById.remove("log-retained")
            advanceUntilIdle()
            assertEquals(secondRetainedEntry, vm.uiState.value.selectedLogEntry)
            assertEquals(rawJson2, (vm.uiState.value.selectedLogPayloadState as LogPayloadLoadState.Loaded).rawJson)

            // 5. Dismissing while a load is in flight cancels it and resets to Idle
            val gateDismiss = CompletableDeferred<Unit>()
            store.readGatesById["log-retained"] = gateDismiss
            vm.openLog(retainedEntry)
            advanceUntilIdle()
            assertEquals(LogPayloadLoadState.Loading, vm.uiState.value.selectedLogPayloadState)

            vm.dismissLogDetail()
            gateDismiss.complete(Unit)
            store.readGatesById.remove("log-retained")
            advanceUntilIdle()
            assertNull(vm.uiState.value.selectedLogEntry)
            assertEquals(LogPayloadLoadState.Idle, vm.uiState.value.selectedLogPayloadState)
        }

    @Test
    fun `formatByteSize formats negative, bytes, kilobytes, and megabytes cleanly`() {
        assertEquals("0 B", formatByteSize(-10, Locale.US))
        assertEquals("0 B", formatByteSize(0, Locale.US))
        assertEquals("512 B", formatByteSize(512, Locale.US))
        assertEquals("1023 B", formatByteSize(1023, Locale.US))
        assertEquals("1.0 KB", formatByteSize(1024, Locale.US))
        assertEquals("4.2 KB", formatByteSize(4_301, Locale.US))
        assertEquals("1.5 MB", formatByteSize(1_572_864, Locale.US))
    }

    @Test
    fun `formatPayloadJsonForDisplay falls back to raw text on malformed JSON and splits CRLF lines cleanly`() {
        val malformed = "line1\r\nline2\r\n{broken json"
        val result = formatPayloadJsonForDisplay(malformed)
        assertEquals(malformed, result.rawJson)
        assertEquals(malformed, result.prettyJson)
        assertEquals(listOf("line1", "line2", "{broken json"), result.lines)
    }
}
