package me.azraftaohid.usagehook.ui.webhooks

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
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
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.UrlValidator
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.data.WebhookEndpoint
import me.azraftaohid.usagehook.sync.ActiveSyncState
import me.azraftaohid.usagehook.sync.MultiSyncOutcome
import me.azraftaohid.usagehook.sync.SyncCoordinator
import me.azraftaohid.usagehook.usage.UsagePermissionHelper

data class WebhookItemUiState(
    val endpoint: WebhookEndpoint,
    val maskedUrl: String,
    val isCleartextHttp: Boolean,
    val lastDelivery: DeliveryLogEntry?
)

data class WebhooksUiState(
    val webhooks: List<WebhookEndpoint> = emptyList(),
    val webhookItems: List<WebhookItemUiState> = emptyList(),
    val credentialsCorrupted: Boolean = false,
    val hasUsagePermission: Boolean = false,
    val activeSyncState: ActiveSyncState? = null,
    val syncingWebhookId: String? = null,
    val isSyncingAll: Boolean = false,
    val snackbarMessage: String? = null
) {
    val isAnySyncActive: Boolean
        get() = activeSyncState != null
}

private data class WebhooksEphemeralState(
    val hasUsagePermission: Boolean = false,
    val snackbarMessage: String? = null
)

class WebhooksViewModel(
    private val settingsRepository: SettingsStore,
    private val syncCoordinator: SyncCoordinator,
    private val applicationScope: CoroutineScope,
    private val permissionChecker: () -> Boolean
) : ViewModel() {

    private val ephemeralState = MutableStateFlow(
        WebhooksEphemeralState(hasUsagePermission = permissionChecker())
    )

    val uiState: StateFlow<WebhooksUiState> = combine(
        settingsRepository.settingsFlow,
        syncCoordinator.activeSyncState,
        ephemeralState
    ) { settings, activeSync, ephemeral ->
        buildUiState(settings, activeSync, ephemeral)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = WebhooksUiState(hasUsagePermission = permissionChecker())
    )

    fun refreshPermission() {
        val granted = permissionChecker()
        ephemeralState.update { it.copy(hasUsagePermission = granted) }
    }

    fun saveWebhook(
        id: String? = null,
        name: String,
        url: String,
        headers: List<CustomHeader>,
        enabled: Boolean
    ): ValidationResult {
        val nameValidation = UrlValidator.validateWebhookName(name)
        if (nameValidation is ValidationResult.Invalid) {
            return nameValidation
        }

        val urlValidation = UrlValidator.validateWebhookUrl(url)
        if (urlValidation is ValidationResult.Invalid) {
            return urlValidation
        }

        val validatedHeaders = mutableListOf<CustomHeader>()
        for (header in headers) {
            val cleaned = CustomHeader(name = header.name.trim(), value = header.value.trim())
            val headerValidation = UrlValidator.validateCustomHeader(cleaned, validatedHeaders)
            if (headerValidation is ValidationResult.Invalid) {
                return headerValidation
            }
            validatedHeaders.add(cleaned)
        }

        val cleanName = name.trim()
        val cleanUrl = url.trim()

        applicationScope.launch {
            val currentSettings = settingsRepository.getCurrentSettings()
            val existing = id?.let { targetId ->
                currentSettings.webhooks.firstOrNull { it.id == targetId }
            }
            val urlChangedWithWatermark = existing != null &&
                existing.url != cleanUrl &&
                existing.lastFinalizedDate != null

            settingsRepository.upsertWebhook(
                id = id,
                name = cleanName,
                url = cleanUrl,
                headers = validatedHeaders,
                enabled = enabled
            )

            val feedback = when {
                existing == null -> "Webhook added."
                urlChangedWithWatermark -> "Webhook updated. Sync watermark reset for new URL."
                else -> "Webhook updated."
            }
            showSnackbar(feedback)
        }

        return ValidationResult.Valid
    }

    fun toggleWebhookEnabled(id: String, enabled: Boolean) {
        applicationScope.launch {
            settingsRepository.setWebhookEnabled(id, enabled)
        }
    }

    fun deleteWebhook(id: String) {
        applicationScope.launch {
            settingsRepository.deleteWebhook(id)
            showSnackbar("Webhook deleted.")
        }
    }

    fun testWebhook(id: String) {
        launchSyncAction {
            syncCoordinator.runTestWebhook(id)
        }
    }

    fun syncWebhookNow(id: String) {
        launchSyncAction {
            syncCoordinator.runSyncWebhook(id, SyncTrigger.MANUAL)
        }
    }

    fun backfillWebhook(id: String) {
        launchSyncAction {
            syncCoordinator.runSyncWebhook(id, SyncTrigger.BACKFILL)
        }
    }

    fun resetCorruptedCredentials() {
        applicationScope.launch {
            settingsRepository.resetCorruptedCredentials()
            showSnackbar("Corrupted credentials cleared. Add your webhooks again.")
        }
    }

    fun consumeSnackbar() {
        ephemeralState.update { it.copy(snackbarMessage = null) }
    }

    private fun launchSyncAction(block: suspend () -> MultiSyncOutcome) {
        if (syncCoordinator.activeSyncState.value != null) return

        // Execute in AppContainer.applicationScope so navigation/backgrounding never cancels in-flight POSTs.
        applicationScope.launch {
            val outcome = block()
            val message = when {
                outcome.skippedReason != null -> outcome.skippedReason
                outcome.results.size == 1 -> outcome.results.first().entry.message
                outcome.results.isNotEmpty() ->
                    "Synced ${outcome.succeededCount}/${outcome.results.size} webhook(s)."
                else -> "Sync finished."
            }
            showSnackbar(message)
        }
    }

    private fun showSnackbar(message: String) {
        ephemeralState.update { it.copy(snackbarMessage = message) }
    }

    private fun buildUiState(
        settings: AppSettings,
        activeSync: ActiveSyncState?,
        ephemeral: WebhooksEphemeralState
    ): WebhooksUiState {
        val items = settings.webhooks.map { endpoint ->
            WebhookItemUiState(
                endpoint = endpoint,
                maskedUrl = UrlValidator.maskWebhookUrl(endpoint.url),
                isCleartextHttp = endpoint.isCleartextHttp,
                lastDelivery = settings.deliveryLogs.firstOrNull { it.webhookId == endpoint.id }
            )
        }

        return WebhooksUiState(
            webhooks = settings.webhooks,
            webhookItems = items,
            credentialsCorrupted = settings.credentialsCorrupted,
            hasUsagePermission = ephemeral.hasUsagePermission,
            activeSyncState = activeSync,
            syncingWebhookId = activeSync?.webhookId,
            isSyncingAll = activeSync != null && activeSync.webhookId == null,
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
                if (modelClass.isAssignableFrom(WebhooksViewModel::class.java)) {
                    return WebhooksViewModel(
                        settingsRepository = container.settingsRepository,
                        syncCoordinator = container.syncCoordinator,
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
