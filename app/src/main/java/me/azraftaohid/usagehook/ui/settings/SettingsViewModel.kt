package me.azraftaohid.usagehook.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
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
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.sync.SyncScheduleController
import me.azraftaohid.usagehook.usage.UsagePermissionHelper

data class SettingsUiState(
    val autoSyncEnabled: Boolean = false,
    val syncInterval: SyncInterval = SyncInterval.DEFAULT,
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
)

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

    private val scheduleMutex = Mutex()
    private val ephemeralState = MutableStateFlow(
        SettingsEphemeralState(hasUsagePermission = permissionChecker())
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settingsFlow,
        syncScheduler.observeWorkInfo(),
        ephemeralState
    ) { settings, workInfo, ephemeral ->
        buildUiState(settings, workInfo, ephemeral)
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
            scheduleMutex.withLock {
                settingsRepository.setAutoSyncEnabled(enabled)
                val updated = settingsRepository.getCurrentSettings()
                syncScheduler.syncSchedule(
                    enabled = updated.autoSyncEnabled,
                    interval = updated.syncInterval,
                    wifiOnly = updated.wifiOnly
                )
            }
            showSnackbar(
                if (enabled) "Automatic sync enabled." else "Automatic sync paused."
            )
        }
    }

    fun setSyncInterval(interval: SyncInterval) {
        applicationScope.launch {
            scheduleMutex.withLock {
                settingsRepository.setSyncInterval(interval)
                val updated = settingsRepository.getCurrentSettings()
                syncScheduler.syncSchedule(
                    enabled = updated.autoSyncEnabled,
                    interval = updated.syncInterval,
                    wifiOnly = updated.wifiOnly
                )
            }
        }
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        applicationScope.launch {
            scheduleMutex.withLock {
                settingsRepository.setWifiOnly(wifiOnly)
                val updated = settingsRepository.getCurrentSettings()
                syncScheduler.syncSchedule(
                    enabled = updated.autoSyncEnabled,
                    interval = updated.syncInterval,
                    wifiOnly = updated.wifiOnly
                )
            }
        }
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
        workInfo: WorkInfo?,
        ephemeral: SettingsEphemeralState
    ): SettingsUiState {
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

        return SettingsUiState(
            autoSyncEnabled = settings.autoSyncEnabled,
            syncInterval = settings.syncInterval,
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
