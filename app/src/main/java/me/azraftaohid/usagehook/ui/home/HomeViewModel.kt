package me.azraftaohid.usagehook.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.azraftaohid.usagehook.AppContainer
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.sync.ActiveSyncState
import me.azraftaohid.usagehook.sync.SyncCoordinator
import me.azraftaohid.usagehook.sync.SyncScheduleController
import me.azraftaohid.usagehook.ui.logs.LogPayloadLoadState
import me.azraftaohid.usagehook.ui.logs.loadDeliveryLogPayload
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.UsageDataSource
import me.azraftaohid.usagehook.usage.UsagePermissionHelper
import me.azraftaohid.usagehook.usage.UsageReadResult
import me.azraftaohid.usagehook.usage.UsageStatsReader

data class HomeUiState(
    val hasUsagePermission: Boolean = false,
    val credentialsCorrupted: Boolean = false,
    val autoSyncEnabled: Boolean = false,
    val syncInterval: SyncInterval = SyncInterval.DEFAULT,
    val wifiOnly: Boolean = false,
    val nextScheduledAtMs: Long? = null,
    val enabledWebhooksCount: Int = 0,
    val totalWebhooksCount: Int = 0,
    val latestSyncAtMs: Long? = null,
    val recentDeliveries: List<DeliveryLogEntry> = emptyList(),
    val activeSyncState: ActiveSyncState? = null,
    val isLoadingUsage: Boolean = false,
    val isUserLocked: Boolean = false,
    val usageErrorMessage: String? = null,
    val recentSnapshots: List<DailyUsageSnapshot> = emptyList(),
    val todaySnapshot: DailyUsageSnapshot? = null,
    val selectedLogEntry: DeliveryLogEntry? = null,
    val selectedLogPayloadState: LogPayloadLoadState = LogPayloadLoadState.Idle,
    val snackbarMessage: String? = null
) {
    val isAnySyncActive: Boolean
        get() = activeSyncState != null

    val canSyncAll: Boolean
        get() = hasUsagePermission &&
            !credentialsCorrupted &&
            enabledWebhooksCount > 0 &&
            !isAnySyncActive
}

private data class HomeEphemeralState(
    val hasUsagePermission: Boolean = false,
    val isLoadingUsage: Boolean = false,
    val isUserLocked: Boolean = false,
    val usageErrorMessage: String? = null,
    val recentSnapshots: List<DailyUsageSnapshot> = emptyList(),
    val todaySnapshot: DailyUsageSnapshot? = null,
    val selectedLogEntry: DeliveryLogEntry? = null,
    val selectedLogPayloadState: LogPayloadLoadState = LogPayloadLoadState.Idle,
    val snackbarMessage: String? = null
)

class HomeViewModel(
    private val settingsRepository: SettingsStore,
    private val syncCoordinator: SyncCoordinator,
    private val syncScheduler: SyncScheduleController,
    private val usageStatsReader: UsageDataSource,
    private val applicationScope: CoroutineScope,
    private val permissionChecker: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {

    private var usageRefreshJob: Job? = null
    private var payloadLoadJob: Job? = null
    private val ephemeralState = MutableStateFlow(
        HomeEphemeralState(hasUsagePermission = permissionChecker())
    )

    val uiState: StateFlow<HomeUiState> = combine(
        settingsRepository.settingsFlow,
        syncScheduler.observeWorkInfo(),
        syncCoordinator.activeSyncState,
        ephemeralState
    ) { settings, workInfo, activeSync, ephemeral ->
        buildUiState(settings, workInfo, activeSync, ephemeral)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HomeUiState(hasUsagePermission = permissionChecker())
    )

    init {
        refresh()
    }

    fun refresh() {
        val granted = permissionChecker()
        if (!granted) {
            usageRefreshJob?.cancel()
            ephemeralState.update {
                it.copy(
                    hasUsagePermission = false,
                    isLoadingUsage = false,
                    isUserLocked = false,
                    usageErrorMessage = null,
                    recentSnapshots = emptyList(),
                    todaySnapshot = null
                )
            }
            return
        }

        usageRefreshJob?.cancel()
        ephemeralState.update {
            it.copy(
                hasUsagePermission = true,
                isLoadingUsage = it.recentSnapshots.isEmpty(),
                usageErrorMessage = null
            )
        }

        usageRefreshJob = viewModelScope.launch {
            val readResult = withContext(ioDispatcher) {
                usageStatsReader.readRecentSnapshots(maxDays = UsageStatsReader.DEFAULT_RECENT_DAYS)
            }
            applyUsageReadResult(readResult)
        }
    }

    fun syncAllNow() {
        if (syncCoordinator.activeSyncState.value != null) return

        // Execute in AppContainer.applicationScope so navigation/backgrounding never cancels in-flight POSTs.
        applicationScope.launch {
            val outcome = syncCoordinator.runSyncAll(SyncTrigger.MANUAL)
            val feedback = when {
                outcome.skippedReason != null -> outcome.skippedReason
                outcome.results.size == 1 -> outcome.results.first().entry.message
                outcome.results.isNotEmpty() && outcome.hasAnyFailure ->
                    "Synced ${outcome.succeededCount}/${outcome.results.size} webhooks (${outcome.failedCount} failed)."
                outcome.results.isNotEmpty() ->
                    "Synced ${outcome.succeededCount}/${outcome.results.size} webhooks."
                else -> "Sync finished."
            }
            showSnackbar(feedback)
            refresh()
        }
    }

    fun openLog(entry: DeliveryLogEntry) {
        payloadLoadJob?.cancel()
        if (!entry.hasPayload) {
            payloadLoadJob = null
            ephemeralState.update {
                it.copy(
                    selectedLogEntry = entry,
                    selectedLogPayloadState = LogPayloadLoadState.NotRetained
                )
            }
            return
        }

        ephemeralState.update {
            it.copy(
                selectedLogEntry = entry,
                selectedLogPayloadState = LogPayloadLoadState.Loading
            )
        }
        payloadLoadJob = viewModelScope.launch {
            val loadedState = loadDeliveryLogPayload(
                entry = entry,
                settingsRepository = settingsRepository,
                computeDispatcher = computeDispatcher
            )
            ephemeralState.update { current ->
                if (current.selectedLogEntry?.id == entry.id) {
                    current.copy(selectedLogPayloadState = loadedState)
                } else {
                    current
                }
            }
        }
    }

    fun dismissLogDetail() {
        payloadLoadJob?.cancel()
        payloadLoadJob = null
        ephemeralState.update {
            it.copy(
                selectedLogEntry = null,
                selectedLogPayloadState = LogPayloadLoadState.Idle
            )
        }
    }

    fun consumeSnackbar() {
        ephemeralState.update { it.copy(snackbarMessage = null) }
    }

    private fun showSnackbar(message: String) {
        ephemeralState.update { it.copy(snackbarMessage = message) }
    }

    private fun applyUsageReadResult(result: UsageReadResult) {
        when (result) {
            is UsageReadResult.Success -> {
                val snapshots = result.snapshots
                val today = snapshots.lastOrNull { !it.isFinal } ?: snapshots.lastOrNull()
                ephemeralState.update {
                    it.copy(
                        hasUsagePermission = true,
                        isLoadingUsage = false,
                        isUserLocked = false,
                        usageErrorMessage = null,
                        recentSnapshots = snapshots,
                        todaySnapshot = today
                    )
                }
            }

            UsageReadResult.UserLocked -> {
                ephemeralState.update {
                    it.copy(
                        isLoadingUsage = false,
                        isUserLocked = true,
                        usageErrorMessage = null
                    )
                }
            }

            UsageReadResult.PermissionMissing -> {
                ephemeralState.update {
                    it.copy(
                        hasUsagePermission = false,
                        isLoadingUsage = false,
                        isUserLocked = false,
                        usageErrorMessage = null,
                        recentSnapshots = emptyList(),
                        todaySnapshot = null
                    )
                }
            }

            is UsageReadResult.Error -> {
                ephemeralState.update {
                    it.copy(
                        isLoadingUsage = false,
                        isUserLocked = false,
                        usageErrorMessage = result.message
                    )
                }
            }
        }
    }

    private fun buildUiState(
        settings: AppSettings,
        workInfo: WorkInfo?,
        activeSync: ActiveSyncState?,
        ephemeral: HomeEphemeralState
    ): HomeUiState {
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

        val latestSyncAtMs = listOfNotNull(
            settings.deliveryLogs.firstOrNull()?.timestampMs,
            settings.webhooks.mapNotNull { it.lastSyncedAtMs }.maxOrNull()
        ).maxOrNull()

        return HomeUiState(
            hasUsagePermission = ephemeral.hasUsagePermission,
            credentialsCorrupted = settings.credentialsCorrupted,
            autoSyncEnabled = settings.autoSyncEnabled,
            syncInterval = settings.syncInterval,
            wifiOnly = settings.wifiOnly,
            nextScheduledAtMs = nextScheduleMs,
            enabledWebhooksCount = settings.webhooks.count { it.enabled },
            totalWebhooksCount = settings.webhooks.size,
            latestSyncAtMs = latestSyncAtMs,
            recentDeliveries = settings.deliveryLogs.take(RECENT_DELIVERIES_LIMIT),
            activeSyncState = activeSync,
            isLoadingUsage = ephemeral.isLoadingUsage,
            isUserLocked = ephemeral.isUserLocked,
            usageErrorMessage = ephemeral.usageErrorMessage,
            recentSnapshots = ephemeral.recentSnapshots,
            todaySnapshot = ephemeral.todaySnapshot,
            selectedLogEntry = ephemeral.selectedLogEntry,
            selectedLogPayloadState = ephemeral.selectedLogPayloadState,
            snackbarMessage = ephemeral.snackbarMessage
        )
    }

    companion object {
        const val RECENT_DELIVERIES_LIMIT = 4

        fun provideFactory(
            appContext: Context,
            container: AppContainer
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            private val applicationContext = appContext.applicationContext

            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(HomeViewModel::class.java)) {
                    return HomeViewModel(
                        settingsRepository = container.settingsRepository,
                        syncCoordinator = container.syncCoordinator,
                        syncScheduler = container.syncScheduler,
                        usageStatsReader = container.usageStatsReader,
                        applicationScope = container.applicationScope,
                        permissionChecker = {
                            UsagePermissionHelper.hasUsageStatsPermission(applicationContext)
                        }
                    ) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
