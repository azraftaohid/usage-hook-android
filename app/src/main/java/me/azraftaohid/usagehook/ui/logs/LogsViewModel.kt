package me.azraftaohid.usagehook.ui.logs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
import me.azraftaohid.usagehook.AppContainer
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsStore

data class WebhookFilterOption(
    val id: String,
    val name: String
)

data class LogsUiState(
    val allLogsCount: Int = 0,
    val filteredLogs: List<DeliveryLogEntry> = emptyList(),
    val webhooks: List<WebhookFilterOption> = emptyList(),
    val selectedWebhookId: String? = null,
    val selectedOutcome: DeliveryOutcome? = null,
    val selectedLogEntry: DeliveryLogEntry? = null,
    val selectedLogPayloadState: LogPayloadLoadState = LogPayloadLoadState.Idle,
    val snackbarMessage: String? = null
) {
    val hasActiveFilters: Boolean
        get() = selectedWebhookId != null || selectedOutcome != null
}

private data class LogsFilterState(
    val selectedWebhookId: String? = null,
    val selectedOutcome: DeliveryOutcome? = null,
    val selectedLogEntry: DeliveryLogEntry? = null,
    val selectedLogPayloadState: LogPayloadLoadState = LogPayloadLoadState.Idle,
    val snackbarMessage: String? = null
)

class LogsViewModel(
    private val settingsRepository: SettingsStore,
    private val applicationScope: CoroutineScope,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {

    private var payloadLoadJob: Job? = null
    private val filterState = MutableStateFlow(LogsFilterState())

    val uiState: StateFlow<LogsUiState> = combine(
        settingsRepository.settingsFlow,
        filterState
    ) { settings, filters ->
        buildUiState(settings, filters)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LogsUiState()
    )

    fun setWebhookFilter(webhookId: String?) {
        filterState.update { it.copy(selectedWebhookId = webhookId) }
    }

    fun setOutcomeFilter(outcome: DeliveryOutcome?) {
        filterState.update { it.copy(selectedOutcome = outcome) }
    }

    fun clearFilters() {
        filterState.update {
            it.copy(
                selectedWebhookId = null,
                selectedOutcome = null
            )
        }
    }

    fun openLog(entry: DeliveryLogEntry) {
        payloadLoadJob?.cancel()
        if (!entry.hasPayload) {
            payloadLoadJob = null
            filterState.update {
                it.copy(
                    selectedLogEntry = entry,
                    selectedLogPayloadState = LogPayloadLoadState.NotRetained
                )
            }
            return
        }

        filterState.update {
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
            filterState.update { current ->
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
        filterState.update {
            it.copy(
                selectedLogEntry = null,
                selectedLogPayloadState = LogPayloadLoadState.Idle
            )
        }
    }

    fun clearLogs() {
        dismissLogDetail()
        applicationScope.launch {
            settingsRepository.clearDeliveryLogs()
            filterState.update { it.copy(snackbarMessage = "Delivery logs cleared.") }
        }
    }

    fun consumeSnackbar() {
        filterState.update { it.copy(snackbarMessage = null) }
    }

    private fun buildUiState(
        settings: AppSettings,
        filters: LogsFilterState
    ): LogsUiState {
        val webhookOptions = settings.webhooks.map { endpoint ->
            WebhookFilterOption(id = endpoint.id, name = endpoint.name)
        }
        val effectiveWebhookId = filters.selectedWebhookId?.takeIf { selectedId ->
            webhookOptions.any { it.id == selectedId }
        }

        val filtered = settings.deliveryLogs.filter { entry ->
            val matchesWebhook = effectiveWebhookId == null || entry.webhookId == effectiveWebhookId
            val matchesOutcome = filters.selectedOutcome == null || entry.outcome == filters.selectedOutcome
            matchesWebhook && matchesOutcome
        }

        return LogsUiState(
            allLogsCount = settings.deliveryLogs.size,
            filteredLogs = filtered,
            webhooks = webhookOptions,
            selectedWebhookId = effectiveWebhookId,
            selectedOutcome = filters.selectedOutcome,
            selectedLogEntry = filters.selectedLogEntry,
            selectedLogPayloadState = filters.selectedLogPayloadState,
            snackbarMessage = filters.snackbarMessage
        )
    }

    companion object {
        fun provideFactory(
            container: AppContainer
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(LogsViewModel::class.java)) {
                    return LogsViewModel(
                        settingsRepository = container.settingsRepository,
                        applicationScope = container.applicationScope
                    ) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
