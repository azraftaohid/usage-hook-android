package me.azraftaohid.usagehook.ui.webhooks

import android.content.Context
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
import kotlinx.coroutines.withContext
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
import me.azraftaohid.usagehook.usage.RetentionProbeResult
import me.azraftaohid.usagehook.usage.UsageDataSource
import me.azraftaohid.usagehook.usage.UsagePermissionHelper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

sealed interface BackfillProbeUiState {
    data object Idle : BackfillProbeUiState
    data class Loading(val webhookId: String) : BackfillProbeUiState
    data class Ready(
        val webhookId: String,
        val earliestRetainedDate: LocalDate?,
        val earliestEventDate: LocalDate?,
        val earliestDailyStatsDate: LocalDate?,
        val pastDaysCount: Int,
        val summaryOnlyDaysCount: Int,
        val rangeEndDate: LocalDate? = null
    ) : BackfillProbeUiState
    data class UserLocked(val webhookId: String) : BackfillProbeUiState
    data class PermissionMissing(val webhookId: String) : BackfillProbeUiState
    data class Error(val webhookId: String, val message: String) : BackfillProbeUiState
}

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
    val backfillProbeState: BackfillProbeUiState = BackfillProbeUiState.Idle,
    val snackbarMessage: String? = null
) {
    val isAnySyncActive: Boolean
        get() = activeSyncState != null

    val enabledWebhooksCount: Int
        get() = webhooks.count { it.enabled }

    val canSyncAll: Boolean
        get() = hasUsagePermission &&
            !credentialsCorrupted &&
            enabledWebhooksCount > 0 &&
            !isAnySyncActive
}

private data class WebhooksEphemeralState(
    val hasUsagePermission: Boolean = false,
    val backfillProbeState: BackfillProbeUiState = BackfillProbeUiState.Idle,
    val snackbarMessage: String? = null
)

private data class CachedBackfillProbe(
    val webhookId: String,
    val result: RetentionProbeResult.Success,
    val probedAtMs: Long
)

class WebhooksViewModel(
    private val settingsRepository: SettingsStore,
    private val syncCoordinator: SyncCoordinator,
    private val usageStatsReader: UsageDataSource,
    private val applicationScope: CoroutineScope,
    private val permissionChecker: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault
) : ViewModel() {

    private var backfillProbeJob: Job? = null
    private var cachedBackfillProbe: CachedBackfillProbe? = null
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
        if (ephemeralState.value.backfillProbeState.targetWebhookId() == id) {
            dismissBackfillPrompt()
        }
        applicationScope.launch {
            settingsRepository.deleteWebhook(id)
            showSnackbar("Webhook deleted.")
        }
    }

    fun testWebhook(id: String) {
        val zoneId = zoneProvider()
        launchSyncAction {
            syncCoordinator.runTestWebhook(id, zoneId = zoneId)
        }
    }

    fun syncAllNow() {
        val zoneId = zoneProvider()
        launchSyncAction {
            syncCoordinator.runSyncAll(SyncTrigger.MANUAL, zoneId = zoneId)
        }
    }

    fun syncWebhookNow(id: String) {
        val zoneId = zoneProvider()
        launchSyncAction {
            syncCoordinator.runSyncWebhook(id, SyncTrigger.MANUAL, zoneId = zoneId)
        }
    }

    fun prepareBackfill(webhookId: String) {
        backfillProbeJob?.cancel()
        cachedBackfillProbe = null
        ephemeralState.update {
            it.copy(backfillProbeState = BackfillProbeUiState.Loading(webhookId))
        }
        backfillProbeJob = viewModelScope.launch {
            val nowMs = clockMs()
            val zoneId = zoneProvider()
            val probeResult = withContext(ioDispatcher) {
                usageStatsReader.probeEarliestRetainedDate(nowMs = nowMs, zoneId = zoneId)
            }
            cachedBackfillProbe = if (probeResult is RetentionProbeResult.Success) {
                CachedBackfillProbe(
                    webhookId = webhookId,
                    result = probeResult,
                    probedAtMs = nowMs
                )
            } else {
                null
            }
            val mappedState = mapProbeResult(
                webhookId = webhookId,
                result = probeResult,
                nowMs = nowMs,
                zoneId = zoneId
            )
            ephemeralState.update { it.copy(backfillProbeState = mappedState) }
        }
    }

    fun dismissBackfillPrompt() {
        backfillProbeJob?.cancel()
        backfillProbeJob = null
        cachedBackfillProbe = null
        ephemeralState.update { it.copy(backfillProbeState = BackfillProbeUiState.Idle) }
    }

    fun backfillWebhook(id: String) {
        val cached = cachedBackfillProbe
        val nowMs = clockMs()
        val freshProbe = if (
            cached != null &&
            cached.webhookId == id &&
            (nowMs - cached.probedAtMs) in 0L until PROBE_CACHE_TTL_MS
        ) {
            cached.result
        } else {
            null
        }
        dismissBackfillPrompt()
        val zoneId = zoneProvider()
        launchSyncAction {
            syncCoordinator.runSyncWebhook(
                webhookId = id,
                trigger = SyncTrigger.BACKFILL,
                zoneId = zoneId,
                prefetchedProbe = freshProbe
            )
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
                outcome.results.size == 1 -> outcome.results.first().summary.ifBlank {
                    outcome.results.first().entry.message
                }
                outcome.results.isNotEmpty() && outcome.hasAnyFailure ->
                    "Synced ${outcome.succeededCount}/${outcome.results.size} webhooks (${outcome.failedCount} failed)."
                outcome.results.isNotEmpty() ->
                    "Synced ${outcome.succeededCount}/${outcome.results.size} webhooks."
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
            backfillProbeState = ephemeral.backfillProbeState,
            snackbarMessage = ephemeral.snackbarMessage
        )
    }

    private fun mapProbeResult(
        webhookId: String,
        result: RetentionProbeResult,
        nowMs: Long,
        zoneId: ZoneId
    ): BackfillProbeUiState {
        return when (result) {
            RetentionProbeResult.UserLocked -> BackfillProbeUiState.UserLocked(webhookId)
            RetentionProbeResult.PermissionMissing -> BackfillProbeUiState.PermissionMissing(webhookId)
            is RetentionProbeResult.Error -> BackfillProbeUiState.Error(
                webhookId = webhookId,
                message = result.message
            )
            is RetentionProbeResult.Success -> {
                val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
                val yesterday = today.minusDays(1L)
                val maxRetentionStart = today.minusDays(SyncCoordinator.MAX_HISTORY_PAST_DAYS)

                if (result.observedEventDates != null || result.observedDailyStatsDates != null) {
                    val observedEventsInPast = result.observedEventDates
                        .orEmpty()
                        .filter { date -> !date.isBefore(maxRetentionStart) && date.isBefore(today) }
                        .toSet()
                    val observedDailyInPast = result.observedDailyStatsDates
                        .orEmpty()
                        .filter { date -> !date.isBefore(maxRetentionStart) && date.isBefore(today) }
                        .toSet()
                    val allObservedPast = observedEventsInPast + observedDailyInPast
                    val pastDaysCount = allObservedPast.size
                    val summaryOnlyDaysCount = (observedDailyInPast - observedEventsInPast).size

                    BackfillProbeUiState.Ready(
                        webhookId = webhookId,
                        earliestRetainedDate = allObservedPast.minOrNull() ?: result.earliestRetainedDate,
                        earliestEventDate = result.earliestEventDate,
                        earliestDailyStatsDate = result.earliestDailyStatsDate,
                        pastDaysCount = pastDaysCount,
                        summaryOnlyDaysCount = summaryOnlyDaysCount,
                        rangeEndDate = allObservedPast.maxOrNull()
                    )
                } else {
                    val clampedEarliest = result.earliestRetainedDate?.let { earliest ->
                        if (earliest.isBefore(maxRetentionStart)) maxRetentionStart else earliest
                    }

                    val pastDaysCount = if (clampedEarliest == null || clampedEarliest.isAfter(yesterday)) {
                        0
                    } else {
                        (ChronoUnit.DAYS.between(clampedEarliest, yesterday) + 1L).toInt().coerceAtLeast(0)
                    }

                    val summaryOnlyDaysCount = when {
                        pastDaysCount == 0 || clampedEarliest == null -> 0
                        result.earliestDailyStatsDate == null -> 0
                        result.earliestEventDate == null -> pastDaysCount
                        !clampedEarliest.isBefore(result.earliestEventDate) -> 0
                        else -> {
                            val dayBeforeEvents = result.earliestEventDate.minusDays(1L)
                            val lastSummaryDay = if (yesterday.isBefore(dayBeforeEvents)) {
                                yesterday
                            } else {
                                dayBeforeEvents
                            }
                            if (clampedEarliest.isAfter(lastSummaryDay)) {
                                0
                            } else {
                                (ChronoUnit.DAYS.between(clampedEarliest, lastSummaryDay) + 1L)
                                    .toInt()
                                    .coerceAtLeast(0)
                            }
                        }
                    }

                    BackfillProbeUiState.Ready(
                        webhookId = webhookId,
                        earliestRetainedDate = if (pastDaysCount > 0) clampedEarliest else result.earliestRetainedDate,
                        earliestEventDate = result.earliestEventDate,
                        earliestDailyStatsDate = result.earliestDailyStatsDate,
                        pastDaysCount = pastDaysCount,
                        summaryOnlyDaysCount = summaryOnlyDaysCount,
                        rangeEndDate = if (pastDaysCount > 0) yesterday else null
                    )
                }
            }
        }
    }

    private fun BackfillProbeUiState.targetWebhookId(): String? = when (this) {
        BackfillProbeUiState.Idle -> null
        is BackfillProbeUiState.Loading -> webhookId
        is BackfillProbeUiState.Ready -> webhookId
        is BackfillProbeUiState.UserLocked -> webhookId
        is BackfillProbeUiState.PermissionMissing -> webhookId
        is BackfillProbeUiState.Error -> webhookId
    }

    companion object {
        internal const val PROBE_CACHE_TTL_MS = 60_000L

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
