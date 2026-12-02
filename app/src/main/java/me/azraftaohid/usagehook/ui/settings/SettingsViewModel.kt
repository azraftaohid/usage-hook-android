package me.azraftaohid.usagehook.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.azraftaohid.usagehook.AppContainer
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.sync.DailyTimeValidationResult
import me.azraftaohid.usagehook.sync.IntervalValidationResult
import me.azraftaohid.usagehook.sync.ScheduleCalculator
import me.azraftaohid.usagehook.sync.ScheduleWorkSnapshot
import me.azraftaohid.usagehook.sync.SyncScheduleController
import me.azraftaohid.usagehook.sync.extractNextScheduledTimeMs
import me.azraftaohid.usagehook.usage.UsagePermissionHelper

data class SettingsUiState(
    val autoSyncEnabled: Boolean = false,
    val scheduleConfig: SyncScheduleConfig = SyncScheduleConfig(),
    val wifiOnly: Boolean = false,
    val nextScheduledAtMs: Long? = null,
    val enabledWebhooksCount: Int = 0,
    val totalWebhooksCount: Int = 0,
    val hasAnyWatermark: Boolean = false,
    val deviceLabel: String = "",
    val hasUsagePermission: Boolean = false,
    val credentialsCorrupted: Boolean = false,
    val deliveryLogsCount: Int = 0,
    val retainSentPayloads: Boolean = true,
    val defaultLauncherPackage: String? = null,
    val snackbarMessage: String? = null
) {
    val hasNoScheduledTimes: Boolean
        get() = scheduleConfig.hasNoScheduledTimes
}

private data class SettingsEphemeralState(
    val hasUsagePermission: Boolean = false,
    val defaultLauncherPackage: String? = null,
    val snackbarMessage: String? = null
)

class SettingsViewModel(
    private val settingsRepository: SettingsStore,
    private val syncScheduler: SyncScheduleController,
    private val applicationScope: CoroutineScope,
    private val permissionChecker: () -> Boolean,
    private val defaultLauncherPackageProvider: () -> String?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private val scheduleUpdateMutex = Mutex()
    private val ephemeralState = MutableStateFlow(
        SettingsEphemeralState(hasUsagePermission = permissionChecker())
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settingsFlow,
        syncScheduler.observeScheduleWork(),
        ephemeralState
    ) { settings, workSnapshot, ephemeral ->
        buildUiState(settings, workSnapshot, ephemeral)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(hasUsagePermission = permissionChecker())
    )

    init {
        refreshRuntimeState()
    }

    fun refreshRuntimeState() {
        val granted = permissionChecker()
        ephemeralState.update { it.copy(hasUsagePermission = granted) }
        viewModelScope.launch {
            val launcherPkg = withContext(ioDispatcher) {
                runCatching { defaultLauncherPackageProvider() }.getOrNull()
            }
            ephemeralState.update { it.copy(defaultLauncherPackage = launcherPkg) }
        }
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        applicationScope.launch {
            scheduleUpdateMutex.withLock {
                settingsRepository.setAutoSyncEnabled(enabled)
                applyCurrentScheduleLocked()
            }
            showSnackbar(
                if (enabled) "Automatic sync enabled." else "Automatic sync paused."
            )
        }
    }

    fun setScheduleMode(mode: SyncScheduleMode) {
        applicationScope.launch {
            scheduleUpdateMutex.withLock {
                settingsRepository.setScheduleMode(mode)
                applyCurrentScheduleLocked()
            }
        }
    }

    fun setSyncIntervalMinutes(minutes: Long): IntervalValidationResult {
        val validation = ScheduleCalculator.validateIntervalMinutes(minutes)
        if (validation !is IntervalValidationResult.Valid) {
            return validation
        }
        applicationScope.launch {
            scheduleUpdateMutex.withLock {
                settingsRepository.setSyncIntervalMinutes(validation.minutes)
                applyCurrentScheduleLocked()
            }
        }
        return validation
    }

    fun saveDailySyncTime(
        candidate: DailySyncTime,
        editingTarget: DailySyncTime? = null
    ): DailyTimeValidationResult {
        val validation = ScheduleCalculator.validateDailyTimeCandidate(
            candidate = candidate,
            existing = uiState.value.scheduleConfig.scheduledTimes,
            editingTarget = editingTarget
        )
        if (validation != DailyTimeValidationResult.Valid) {
            return validation
        }
        applicationScope.launch {
            scheduleUpdateMutex.withLock {
                val current = settingsRepository.getCurrentSettings()
                val recheck = ScheduleCalculator.validateDailyTimeCandidate(
                    candidate = candidate,
                    existing = current.scheduleConfig.scheduledTimes,
                    editingTarget = editingTarget
                )
                if (recheck != DailyTimeValidationResult.Valid) {
                    return@withLock
                }
                settingsRepository.upsertDailySyncTime(
                    candidate = candidate,
                    editingTarget = editingTarget
                )
                applyCurrentScheduleLocked()
            }
        }
        return DailyTimeValidationResult.Valid
    }

    fun removeDailySyncTime(target: DailySyncTime) {
        applicationScope.launch {
            scheduleUpdateMutex.withLock {
                settingsRepository.removeDailySyncTime(target)
                applyCurrentScheduleLocked()
            }
        }
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        applicationScope.launch {
            scheduleUpdateMutex.withLock {
                settingsRepository.setWifiOnly(wifiOnly)
                applyCurrentScheduleLocked()
            }
        }
    }

    private suspend fun applyCurrentScheduleLocked() {
        val updated = settingsRepository.getCurrentSettings()
        syncScheduler.syncSchedule(
            enabled = updated.autoSyncEnabled,
            scheduleConfig = updated.scheduleConfig,
            wifiOnly = updated.wifiOnly
        )
    }

    fun saveDeviceLabel(rawLabel: String) {
        applicationScope.launch {
            settingsRepository.setDeviceLabel(rawLabel)
            showSnackbar("Device label updated.")
        }
    }

    fun resetAllWatermarks() {
        applicationScope.launch {
            settingsRepository.resetAllWatermarks()
            showSnackbar("All sync watermarks reset.")
        }
    }

    fun clearDeliveryLogs() {
        applicationScope.launch {
            settingsRepository.clearDeliveryLogs()
            showSnackbar("Delivery logs cleared.")
        }
    }

    fun setRetainSentPayloads(enabled: Boolean) {
        applicationScope.launch {
            settingsRepository.setRetainSentPayloads(enabled)
        }
    }

    fun resetCorruptedCredentials() {
        applicationScope.launch {
            settingsRepository.resetCorruptedCredentials()
            showSnackbar("Encrypted credentials reset.")
        }
    }

    fun consumeSnackbar() {
        ephemeralState.update { it.copy(snackbarMessage = null) }
    }

    private fun showSnackbar(message: String) {
        ephemeralState.update { it.copy(snackbarMessage = message) }
    }

    private fun buildUiState(
        settings: AppSettings,
        workSnapshot: ScheduleWorkSnapshot,
        ephemeral: SettingsEphemeralState
    ): SettingsUiState {
        val nextScheduleMs = extractNextScheduledTimeMs(settings, workSnapshot)

        return SettingsUiState(
            autoSyncEnabled = settings.autoSyncEnabled,
            scheduleConfig = settings.scheduleConfig,
            wifiOnly = settings.wifiOnly,
            nextScheduledAtMs = nextScheduleMs,
            enabledWebhooksCount = settings.webhooks.count { it.enabled },
            totalWebhooksCount = settings.webhooks.size,
            hasAnyWatermark = settings.webhooks.any { !it.lastFinalizedDate.isNullOrBlank() },
            deviceLabel = settings.deviceLabel,
            hasUsagePermission = ephemeral.hasUsagePermission,
            credentialsCorrupted = settings.credentialsCorrupted,
            deliveryLogsCount = settings.deliveryLogs.size,
            retainSentPayloads = settings.retainSentPayloads,
            defaultLauncherPackage = ephemeral.defaultLauncherPackage,
            snackbarMessage = ephemeral.snackbarMessage
        )
    }

    companion object {
        fun provideFactory(
            appContext: Context,
            container: AppContainer
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            private val applicationContext = appContext.applicationContext

            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
                    return SettingsViewModel(
                        settingsRepository = container.settingsRepository,
                        syncScheduler = container.syncScheduler,
                        applicationScope = container.applicationScope,
                        permissionChecker = {
                            UsagePermissionHelper.hasUsageStatsPermission(applicationContext)
                        },
                        defaultLauncherPackageProvider = {
                            container.appMetadataResolver.resolveDefaultHomeLauncherPackage()
                        }
                    ) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
