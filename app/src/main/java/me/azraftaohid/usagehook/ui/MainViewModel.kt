package me.azraftaohid.usagehook.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.usagehook.AppContainer
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.CustomHeader
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.UrlValidator
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.sync.ActiveSyncState
import me.azraftaohid.usagehook.sync.MultiSyncOutcome
import me.azraftaohid.usagehook.usage.RawEventsExportResult
import me.azraftaohid.usagehook.usage.UsagePermissionHelper
import java.nio.charset.StandardCharsets

enum class StatusPillType {
    PERMISSION_NEEDED,
    SYNCING,
    FAILED,
    ACTIVE,
    PAUSED
}

data class MainUiState(
    val hasUsagePermission: Boolean = false,
    val credentialsCorrupted: Boolean = false,
    val webhookUrl: String = "",
    val maskedWebhookUrl: String = "",
    val isWebhookUrlValid: Boolean = false,
    val savedUrlWarning: String? = null,
    val isCleartextHttp: Boolean = false,
    val customHeaders: List<CustomHeader> = emptyList(),
    val deviceLabel: String = "",
    val autoSyncEnabled: Boolean = false,
    val syncInterval: SyncInterval = SyncInterval.DEFAULT,
    val wifiOnly: Boolean = false,
    val lastSyncedAtMs: Long? = null,
    val todayForegroundMs: Long? = null,
    val nextScheduledAtMs: Long? = null,
    val deliveryLogs: List<DeliveryLogEntry> = emptyList(),
    val isSyncing: Boolean = false,
    val activeTrigger: SyncTrigger? = null,
    val statusPillType: StatusPillType = StatusPillType.PAUSED,
    val lastFailedHttpCode: Int? = null,
    val snackbarMessage: String? = null
)

private data class EphemeralUiState(
    val hasUsagePermission: Boolean = false,
    val todayForegroundMs: Long? = null,
    val snackbarMessage: String? = null
)

class MainViewModel(
    private val appContext: Context,
    private val container: AppContainer
) : ViewModel() {

    private val ephemeralState = MutableStateFlow(
        EphemeralUiState(
            hasUsagePermission = UsagePermissionHelper.hasUsageStatsPermission(appContext)
        )
    )

    val uiState: StateFlow<MainUiState> = combine(
        container.settingsRepository.settingsFlow,
        container.syncScheduler.observeWorkInfo(),
        container.syncCoordinator.activeSyncState,
        ephemeralState
    ) { settings, workInfo, activeSyncState, ephemeral ->
        buildUiState(settings, workInfo, activeSyncState, ephemeral)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = MainUiState(
            hasUsagePermission = UsagePermissionHelper.hasUsageStatsPermission(appContext)
        )
    )

    init {
        refreshRuntimeState()
    }

    fun onResume() {
        refreshRuntimeState()
    }

    fun refreshRuntimeState() {
        val hasPerm = UsagePermissionHelper.hasUsageStatsPermission(appContext)
        ephemeralState.update { it.copy(hasUsagePermission = hasPerm) }

        if (hasPerm) {
            viewModelScope.launch(Dispatchers.IO) {
                val todayMs = container.usageStatsReader.readTodayTotalMs()
                ephemeralState.update { it.copy(todayForegroundMs = todayMs) }
            }
        } else {
            ephemeralState.update { it.copy(todayForegroundMs = null) }
        }
    }

    fun saveWebhookUrl(rawUrl: String): ValidationResult {
        val validation = UrlValidator.validateWebhookUrl(rawUrl)
        if (validation is ValidationResult.Invalid) {
            return validation
        }
        container.applicationScope.launch {
            val currentSettings = container.settingsRepository.getCurrentSettings()
            val primary = currentSettings.webhooks.firstOrNull()
            container.settingsRepository.upsertWebhook(
                id = primary?.id,
                name = primary?.name ?: DEFAULT_WEBHOOK_NAME,
                url = rawUrl,
                headers = primary?.headers ?: emptyList(),
                enabled = primary?.enabled ?: true
            )
            showSnackbar("Webhook URL saved.")
        }
        return ValidationResult.Valid
    }

    fun saveDeviceLabel(rawLabel: String) {
        container.applicationScope.launch {
            container.settingsRepository.setDeviceLabel(rawLabel)
            showSnackbar("Device label updated.")
        }
    }

    fun addCustomHeader(name: String, value: String): ValidationResult {
        val existing = uiState.value.customHeaders
        val candidate = CustomHeader(name = name.trim(), value = value.trim())
        val validation = UrlValidator.validateCustomHeader(candidate, existing)
        if (validation is ValidationResult.Invalid) {
            return validation
        }
        container.applicationScope.launch {
            val currentSettings = container.settingsRepository.getCurrentSettings()
            val primary = currentSettings.webhooks.firstOrNull()
            val currentHeaders = primary?.headers ?: emptyList()
            container.settingsRepository.upsertWebhook(
                id = primary?.id,
                name = primary?.name ?: DEFAULT_WEBHOOK_NAME,
                url = primary?.url.orEmpty(),
                headers = currentHeaders + candidate,
                enabled = primary?.enabled ?: true
            )
        }
        return ValidationResult.Valid
    }

    fun removeCustomHeader(name: String) {
        container.applicationScope.launch {
            val currentSettings = container.settingsRepository.getCurrentSettings()
            val primary = currentSettings.webhooks.firstOrNull() ?: return@launch
            val updated = primary.headers.filterNot {
                it.name.equals(name, ignoreCase = true)
            }
            container.settingsRepository.upsertWebhook(
                id = primary.id,
                name = primary.name,
                url = primary.url,
                headers = updated,
                enabled = primary.enabled
            )
        }
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        val state = uiState.value
        if (enabled && !state.isWebhookUrlValid) {
            showSnackbar("Save a valid webhook URL before enabling Automatic Sync.")
            return
        }
        container.applicationScope.launch {
            container.settingsRepository.setAutoSyncEnabled(enabled)
            container.syncScheduler.syncSchedule(
                enabled = enabled,
                interval = state.syncInterval,
                wifiOnly = state.wifiOnly
            )
        }
    }

    fun setSyncInterval(interval: SyncInterval) {
        val state = uiState.value
        container.applicationScope.launch {
            container.settingsRepository.setSyncInterval(interval)
            if (state.autoSyncEnabled) {
                container.syncScheduler.syncSchedule(
                    enabled = true,
                    interval = interval,
                    wifiOnly = state.wifiOnly
                )
            }
        }
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        val state = uiState.value
        container.applicationScope.launch {
            container.settingsRepository.setWifiOnly(wifiOnly)
            if (state.autoSyncEnabled) {
                container.syncScheduler.syncSchedule(
                    enabled = true,
                    interval = state.syncInterval,
                    wifiOnly = wifiOnly
                )
            }
        }
    }

    fun resetCorruptedCredentials() {
        container.applicationScope.launch {
            container.settingsRepository.resetCorruptedCredentials()
            showSnackbar("Corrupted credentials cleared. Enter your webhook URL again.")
        }
    }

    fun clearDeliveryLogs() {
        container.applicationScope.launch {
            container.settingsRepository.clearDeliveryLogs()
            showSnackbar("Delivery logs cleared.")
        }
    }

    fun syncNow() {
        launchDelivery {
            container.syncCoordinator.runSyncAll(SyncTrigger.MANUAL)
        }
    }

    fun sendTest() {
        launchDelivery {
            val primaryId = container.settingsRepository.getCurrentSettings().webhooks.firstOrNull()?.id
            if (primaryId == null) {
                MultiSyncOutcome(
                    trigger = SyncTrigger.TEST,
                    skippedReason = "Configure a webhook URL before testing."
                )
            } else {
                container.syncCoordinator.runTestWebhook(primaryId)
            }
        }
    }

    fun resendHistory() {
        launchDelivery {
            val primaryId = container.settingsRepository.getCurrentSettings().webhooks.firstOrNull()?.id
            if (primaryId == null) {
                MultiSyncOutcome(
                    trigger = SyncTrigger.BACKFILL,
                    skippedReason = "Configure a webhook URL before backfilling."
                )
            } else {
                container.syncCoordinator.runSyncWebhook(primaryId, SyncTrigger.BACKFILL)
            }
        }
    }

    fun exportRawEventsToUri(uri: Uri) {
        container.applicationScope.launch(Dispatchers.IO) {
            when (val result = container.usageStatsReader.readRawEventsForDebugExport()) {
                is RawEventsExportResult.Success -> {
                    val writeOutcome = runCatching {
                        val output = appContext.contentResolver.openOutputStream(uri)
                            ?: error("Could not open destination file.")
                        output.use { stream ->
                            stream.write(result.jsonContent.toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                    if (writeOutcome.isSuccess) {
                        showSnackbar("Exported ${result.eventCount} raw events (last 48h).")
                    } else {
                        showSnackbar("Failed to write raw events JSON.")
                    }
                }
                RawEventsExportResult.UserLocked -> {
                    showSnackbar("Device is locked; cannot export raw events.")
                }
                RawEventsExportResult.PermissionMissing -> {
                    showSnackbar("Usage Access permission is required to export raw events.")
                }
                is RawEventsExportResult.Error -> {
                    showSnackbar(result.message)
                }
            }
        }
    }

    fun consumeSnackbar() {
        ephemeralState.update { it.copy(snackbarMessage = null) }
    }

    private fun launchDelivery(block: suspend () -> MultiSyncOutcome) {
        if (container.syncCoordinator.activeSyncState.value != null) return

        // Runs strictly in AppContainer.applicationScope so rotation/backgrounding never cancels in-flight POSTs.
        container.applicationScope.launch {
            val outcome = block()
            val message = when {
                outcome.skippedReason != null -> outcome.skippedReason
                outcome.results.size == 1 -> outcome.results.first().entry.message
                outcome.results.isNotEmpty() ->
                    "Synced ${outcome.succeededCount}/${outcome.results.size} webhook(s)."
                else -> "Sync finished."
            }
            ephemeralState.update { state ->
                state.copy(
                    todayForegroundMs = outcome.todayForegroundMs ?: state.todayForegroundMs,
                    snackbarMessage = message
                )
            }
        }
    }

    private fun showSnackbar(message: String) {
        ephemeralState.update { it.copy(snackbarMessage = message) }
    }

    private fun buildUiState(
        settings: AppSettings,
        workInfo: WorkInfo?,
        activeSyncState: ActiveSyncState?,
        ephemeral: EphemeralUiState
    ): MainUiState {
        val primary = settings.webhooks.firstOrNull()
        val rawUrl = primary?.url.orEmpty()
        val urlValidation = if (rawUrl.isBlank()) {
            null
        } else {
            UrlValidator.validateWebhookUrl(rawUrl)
        }
        val isUrlValid = !settings.credentialsCorrupted &&
            rawUrl.isNotBlank() &&
            urlValidation is ValidationResult.Valid

        val savedUrlWarning = if (urlValidation is ValidationResult.Invalid) {
            urlValidation.reason
        } else {
            null
        }

        // Most recent non-test sync determines failure visibility even when WorkManager
        // re-enqueues the PeriodicWorkRequest after retryable failures.
        val latestSyncEntry = settings.deliveryLogs.firstOrNull { it.trigger != SyncTrigger.TEST }
        val lastSyncFailed = latestSyncEntry != null && !latestSyncEntry.isSuccess
        val isSyncing = activeSyncState != null

        val statusPillType = when {
            !ephemeral.hasUsagePermission -> StatusPillType.PERMISSION_NEEDED
            isSyncing -> StatusPillType.SYNCING
            lastSyncFailed -> StatusPillType.FAILED
            settings.autoSyncEnabled -> StatusPillType.ACTIVE
            else -> StatusPillType.PAUSED
        }

        val nextScheduleMs = if (
            settings.autoSyncEnabled &&
            workInfo != null &&
            workInfo.state == WorkInfo.State.ENQUEUED &&
            workInfo.nextScheduleTimeMillis > 0L &&
            workInfo.nextScheduleTimeMillis != Long.MAX_VALUE
        ) {
            workInfo.nextScheduleTimeMillis
        } else {
            null
        }

        return MainUiState(
            hasUsagePermission = ephemeral.hasUsagePermission,
            credentialsCorrupted = settings.credentialsCorrupted,
            webhookUrl = rawUrl,
            maskedWebhookUrl = UrlValidator.maskWebhookUrl(rawUrl),
            isWebhookUrlValid = isUrlValid,
            savedUrlWarning = savedUrlWarning,
            isCleartextHttp = primary?.isCleartextHttp ?: false,
            customHeaders = primary?.headers ?: emptyList(),
            deviceLabel = settings.deviceLabel,
            autoSyncEnabled = settings.autoSyncEnabled,
            syncInterval = settings.syncInterval,
            wifiOnly = settings.wifiOnly,
            lastSyncedAtMs = settings.webhooks.mapNotNull { it.lastSyncedAtMs }.maxOrNull(),
            todayForegroundMs = ephemeral.todayForegroundMs,
            nextScheduledAtMs = nextScheduleMs,
            deliveryLogs = settings.deliveryLogs,
            isSyncing = isSyncing,
            activeTrigger = activeSyncState?.trigger,
            statusPillType = statusPillType,
            lastFailedHttpCode = if (lastSyncFailed) latestSyncEntry.httpCode else null,
            snackbarMessage = ephemeral.snackbarMessage
        )
    }

    companion object {
        private const val DEFAULT_WEBHOOK_NAME = "Default Webhook"

        fun provideFactory(
            appContext: Context,
            container: AppContainer
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                    return MainViewModel(appContext.applicationContext, container) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
