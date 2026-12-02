package me.azraftaohid.usagehook.data

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID

private val Context.usageHookDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "usage_hook_settings"
)

interface SettingsStore {
    val settingsFlow: Flow<AppSettings>

    suspend fun ensureInitialized()

    suspend fun getCurrentSettings(): AppSettings

    suspend fun upsertWebhook(
        id: String? = null,
        name: String,
        url: String,
        headers: List<CustomHeader> = emptyList(),
        enabled: Boolean = true
    ): String

    suspend fun setWebhookEnabled(webhookId: String, enabled: Boolean)

    suspend fun deleteWebhook(webhookId: String)

    suspend fun resetAllWatermarks()

    suspend fun recordWebhookDelivery(
        webhookId: String?,
        entry: DeliveryLogEntry,
        newLastFinalizedDate: String? = null,
        syncedAtMs: Long? = null,
        sentPayloadJson: String? = null
    )

    suspend fun clearDeliveryLogs()

    suspend fun readDeliveryPayload(entryId: String): String?

    suspend fun resetCorruptedCredentials()

    suspend fun setDeviceLabel(label: String)

    suspend fun setAutoSyncEnabled(enabled: Boolean)

    suspend fun setScheduleMode(mode: SyncScheduleMode)

    suspend fun setSyncIntervalMinutes(minutes: Long)

    suspend fun setScheduledTimes(times: List<DailySyncTime>)

    suspend fun upsertDailySyncTime(
        candidate: DailySyncTime,
        editingTarget: DailySyncTime? = null
    )

    suspend fun removeDailySyncTime(target: DailySyncTime)

    suspend fun setWifiOnly(enabled: Boolean)

    suspend fun setRetainSentPayloads(enabled: Boolean)
}

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val cipher: CredentialCipher,
    private val json: Json,
    private val defaultDeviceLabel: String = Build.MODEL.orEmpty().ifBlank { "Android Device" },
    private val payloadStore: PayloadStore = NoOpPayloadStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : SettingsStore {
    constructor(
        context: Context,
        cipher: CredentialCipher,
        json: Json,
        payloadStore: PayloadStore = FilePayloadStore(context.applicationContext)
    ) : this(
        dataStore = context.applicationContext.usageHookDataStore,
        cipher = cipher,
        json = json,
        payloadStore = payloadStore
    )

    private val logStorageMutex = Mutex()

    override val settingsFlow: Flow<AppSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs -> mapPreferencesToSettingsAndRecoverIfNeeded(prefs) }

    override suspend fun ensureInitialized() {
        dataStore.edit { prefs ->
            if (prefs[KEY_DEVICE_ID].isNullOrBlank()) {
                prefs[KEY_DEVICE_ID] = UUID.randomUUID().toString()
            }
            if (prefs[KEY_DEVICE_LABEL] == null) {
                prefs[KEY_DEVICE_LABEL] = defaultDeviceLabel
            }
        }
    }

    override suspend fun getCurrentSettings(): AppSettings {
        ensureInitialized()
        return settingsFlow.first()
    }

    /**
     * Creates or updates a webhook endpoint, storing all webhook secrets as a single encrypted JSON
     * map behind CredentialCipher. If editing an existing webhook and its URL changed, atomically
     * resets only that webhook's lastFinalizedDate = null inside the same DataStore edit.
     */
    override suspend fun upsertWebhook(
        id: String?,
        name: String,
        url: String,
        headers: List<CustomHeader>,
        enabled: Boolean
    ): String {
        val cleanName = name.trim()
        val cleanUrl = url.trim()
        val sanitizedHeaders = headers
            .take(UrlValidator.MAX_CUSTOM_HEADERS)
            .map { CustomHeader(name = it.name.trim(), value = it.value.trim()) }
        val webhookId = id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()

        dataStore.edit { prefs ->
            val metadataList = decodeWebhookMetadata(prefs[KEY_WEBHOOK_METADATA]).toMutableList()
            val secretsMap = decodeSecretsOrEmpty(prefs[KEY_ENCRYPTED_CREDENTIALS]).toMutableMap()

            val existingIndex = metadataList.indexOfFirst { it.id == webhookId }
            if (existingIndex >= 0) {
                val existing = metadataList[existingIndex]
                val urlChanged = secretsMap[webhookId]?.url != cleanUrl
                metadataList[existingIndex] = existing.copy(
                    name = cleanName,
                    enabled = enabled,
                    lastFinalizedDate = if (urlChanged) null else existing.lastFinalizedDate
                )
            } else {
                metadataList.add(
                    WebhookMetadata(
                        id = webhookId,
                        name = cleanName,
                        enabled = enabled,
                        lastFinalizedDate = null,
                        lastSyncedAtMs = null
                    )
                )
            }

            secretsMap[webhookId] = WebhookSecret(url = cleanUrl, headers = sanitizedHeaders)
            val validIds = metadataList.map { it.id }.toSet()
            secretsMap.keys.retainAll(validIds)

            prefs[KEY_WEBHOOK_METADATA] = json.encodeToString(metadataList)
            writeEncryptedSecrets(prefs, secretsMap)
            prefs[KEY_CREDENTIALS_CORRUPTED] = false
        }

        return webhookId
    }

    override suspend fun setWebhookEnabled(webhookId: String, enabled: Boolean) {
        dataStore.edit { prefs ->
            val metadataList = decodeWebhookMetadata(prefs[KEY_WEBHOOK_METADATA]).toMutableList()
            val index = metadataList.indexOfFirst { it.id == webhookId }
            if (index >= 0) {
                metadataList[index] = metadataList[index].copy(enabled = enabled)
                prefs[KEY_WEBHOOK_METADATA] = json.encodeToString(metadataList)
            }
        }
    }

    override suspend fun deleteWebhook(webhookId: String) {
        dataStore.edit { prefs ->
            val metadataList = decodeWebhookMetadata(prefs[KEY_WEBHOOK_METADATA])
                .filterNot { it.id == webhookId }
            val secretsMap = decodeSecretsOrEmpty(prefs[KEY_ENCRYPTED_CREDENTIALS]).toMutableMap()
            secretsMap.remove(webhookId)

            val validIds = metadataList.map { it.id }.toSet()
            secretsMap.keys.retainAll(validIds)

            if (metadataList.isEmpty()) {
                prefs.remove(KEY_WEBHOOK_METADATA)
            } else {
                prefs[KEY_WEBHOOK_METADATA] = json.encodeToString(metadataList)
            }

            if (secretsMap.isEmpty()) {
                prefs.remove(KEY_ENCRYPTED_CREDENTIALS)
            } else {
                writeEncryptedSecrets(prefs, secretsMap)
            }
        }
    }

    override suspend fun resetAllWatermarks() {
        dataStore.edit { prefs ->
            val metadataList = decodeWebhookMetadata(prefs[KEY_WEBHOOK_METADATA])
            if (metadataList.isNotEmpty()) {
                val reset = metadataList.map { it.copy(lastFinalizedDate = null) }
                prefs[KEY_WEBHOOK_METADATA] = json.encodeToString(reset)
            }
        }
    }

    override suspend fun recordWebhookDelivery(
        webhookId: String?,
        entry: DeliveryLogEntry,
        newLastFinalizedDate: String?,
        syncedAtMs: Long?,
        sentPayloadJson: String?
    ) = logStorageMutex.withLock {
        val savedPayloadBytes = if (sentPayloadJson != null && isRetainSentPayloadsEnabled()) {
            withContext(ioDispatcher) {
                payloadStore.save(entry.id, sentPayloadJson)
            }
        } else {
            null
        }
        val entryToRecord = if (savedPayloadBytes != null) {
            entry.copy(hasPayload = true, payloadBytes = savedPayloadBytes)
        } else {
            entry.copy(hasPayload = false, payloadBytes = null)
        }

        var retainedIds: Set<String> = emptySet()
        var wasTrimmed = false
        dataStore.edit { prefs ->
            val existingLogs = decodeDeliveryLogs(prefs[KEY_DELIVERY_LOGS])
            val combinedLogs = listOf(entryToRecord) + existingLogs
            wasTrimmed = combinedLogs.size > MAX_LOG_ENTRIES
            val updatedLogs = combinedLogs.take(MAX_LOG_ENTRIES)
            retainedIds = updatedLogs.map { it.id }.toSet()
            prefs[KEY_DELIVERY_LOGS] = json.encodeToString(updatedLogs)

            if (webhookId != null && (newLastFinalizedDate != null || syncedAtMs != null)) {
                val metadataList = decodeWebhookMetadata(prefs[KEY_WEBHOOK_METADATA]).toMutableList()
                val index = metadataList.indexOfFirst { it.id == webhookId }
                if (index >= 0) {
                    val existing = metadataList[index]
                    val currentWatermark = existing.lastFinalizedDate
                    val nextWatermark = if (
                        newLastFinalizedDate != null &&
                        (currentWatermark == null || newLastFinalizedDate > currentWatermark)
                    ) {
                        newLastFinalizedDate
                    } else {
                        currentWatermark
                    }
                    metadataList[index] = existing.copy(
                        lastFinalizedDate = nextWatermark,
                        lastSyncedAtMs = syncedAtMs ?: existing.lastSyncedAtMs
                    )
                    prefs[KEY_WEBHOOK_METADATA] = json.encodeToString(metadataList)
                }
            }
        }

        if (wasTrimmed || savedPayloadBytes != null) {
            withContext(ioDispatcher) {
                payloadStore.pruneTo(retainedIds)
            }
        }
    }

    override suspend fun clearDeliveryLogs() = logStorageMutex.withLock {
        dataStore.edit { prefs ->
            prefs.remove(KEY_DELIVERY_LOGS)
        }
        withContext(ioDispatcher) {
            payloadStore.clearAll()
        }
    }

    override suspend fun readDeliveryPayload(entryId: String): String? {
        return withContext(ioDispatcher) {
            payloadStore.read(entryId)
        }
    }

    override suspend fun resetCorruptedCredentials() {
        cipher.resetKey()
        dataStore.edit { prefs ->
            prefs.remove(KEY_ENCRYPTED_CREDENTIALS)
            prefs.remove(KEY_WEBHOOK_METADATA)
            prefs[KEY_CREDENTIALS_CORRUPTED] = false
        }
    }

    override suspend fun setDeviceLabel(label: String) {
        val cleaned = label.trim().ifBlank { defaultDeviceLabel }
        dataStore.edit { prefs ->
            prefs[KEY_DEVICE_LABEL] = cleaned
        }
    }

    override suspend fun setAutoSyncEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_SYNC_ENABLED] = enabled
        }
    }

    override suspend fun setScheduleMode(mode: SyncScheduleMode) {
        dataStore.edit { prefs ->
            prefs[KEY_SYNC_SCHEDULE_MODE] = mode.name
        }
    }

    override suspend fun setSyncIntervalMinutes(minutes: Long) {
        val coerced = minutes.coerceIn(
            SyncScheduleConfig.MIN_INTERVAL_MINUTES,
            SyncScheduleConfig.MAX_INTERVAL_MINUTES
        )
        dataStore.edit { prefs ->
            prefs[KEY_SYNC_INTERVAL_MINUTES] = coerced
        }
    }

    override suspend fun setScheduledTimes(times: List<DailySyncTime>) {
        val normalized = SyncScheduleConfig.normalizeDailyTimes(times)
            .take(SyncScheduleConfig.MAX_DAILY_SYNC_TIMES)
        dataStore.edit { prefs ->
            prefs[KEY_SYNC_SCHEDULED_TIMES] = json.encodeToString(normalized)
        }
    }

    override suspend fun upsertDailySyncTime(
        candidate: DailySyncTime,
        editingTarget: DailySyncTime?
    ) {
        dataStore.edit { prefs ->
            val existing = decodeScheduledTimes(prefs[KEY_SYNC_SCHEDULED_TIMES])
            val updated = buildList {
                addAll(
                    if (editingTarget != null) {
                        existing.filterNot { it == editingTarget }
                    } else {
                        existing
                    }
                )
                add(candidate)
            }
            val normalized = SyncScheduleConfig.normalizeDailyTimes(updated)
                .take(SyncScheduleConfig.MAX_DAILY_SYNC_TIMES)
            prefs[KEY_SYNC_SCHEDULED_TIMES] = json.encodeToString(normalized)
        }
    }

    override suspend fun removeDailySyncTime(target: DailySyncTime) {
        dataStore.edit { prefs ->
            val existing = decodeScheduledTimes(prefs[KEY_SYNC_SCHEDULED_TIMES])
            val updated = existing.filterNot { it == target }
            prefs[KEY_SYNC_SCHEDULED_TIMES] = json.encodeToString(updated)
        }
    }

    override suspend fun setWifiOnly(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_WIFI_ONLY] = enabled
        }
    }

    override suspend fun setRetainSentPayloads(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_RETAIN_SENT_PAYLOADS] = enabled
        }
    }

    private suspend fun isRetainSentPayloadsEnabled(): Boolean {
        return dataStore.data
            .catch { exception ->
                if (exception is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw exception
                }
            }
            .map { prefs -> prefs[KEY_RETAIN_SENT_PAYLOADS] ?: true }
            .first()
    }

    private fun writeEncryptedSecrets(
        prefs: MutablePreferences,
        secrets: Map<String, WebhookSecret>
    ) {
        val plaintext = json.encodeToString(secrets)
        val encrypted = try {
            cipher.encrypt(plaintext)
        } catch (_: GeneralSecurityException) {
            cipher.resetKey()
            cipher.encrypt(plaintext)
        }
        prefs[KEY_ENCRYPTED_CREDENTIALS] = encrypted
    }

    private fun decodeSecretsOrEmpty(encrypted: String?): Map<String, WebhookSecret> {
        if (encrypted.isNullOrBlank()) return emptyMap()
        return try {
            val plaintext = cipher.decrypt(encrypted)
            json.decodeFromString<Map<String, WebhookSecret>>(plaintext)
        } catch (_: GeneralSecurityException) {
            emptyMap()
        } catch (_: SerializationException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            emptyMap()
        }
    }

    private fun decodeWebhookMetadata(raw: String?): List<WebhookMetadata> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<WebhookMetadata>>(raw)
        }.getOrDefault(emptyList())
    }

    private suspend fun mapPreferencesToSettingsAndRecoverIfNeeded(prefs: Preferences): AppSettings {
        val encrypted = prefs[KEY_ENCRYPTED_CREDENTIALS]
        var secretsMap: Map<String, WebhookSecret> = emptyMap()
        var corrupted = prefs[KEY_CREDENTIALS_CORRUPTED] ?: false

        if (!encrypted.isNullOrBlank()) {
            try {
                val plaintext = cipher.decrypt(encrypted)
                secretsMap = json.decodeFromString<Map<String, WebhookSecret>>(plaintext)
                corrupted = false
            } catch (_: GeneralSecurityException) {
                corrupted = true
                clearUnreadableCredentials()
            } catch (_: SerializationException) {
                corrupted = true
                clearUnreadableCredentials()
            } catch (_: IllegalArgumentException) {
                corrupted = true
                clearUnreadableCredentials()
            }
        }

        val metadataList = decodeWebhookMetadata(prefs[KEY_WEBHOOK_METADATA])
        val webhooks = if (corrupted) {
            emptyList()
        } else {
            metadataList.mapNotNull { meta ->
                secretsMap[meta.id]?.let { secret ->
                    WebhookEndpoint(
                        id = meta.id,
                        name = meta.name,
                        url = secret.url,
                        headers = secret.headers,
                        enabled = meta.enabled,
                        lastFinalizedDate = meta.lastFinalizedDate,
                        lastSyncedAtMs = meta.lastSyncedAtMs
                    )
                }
            }
        }

        val deviceId = prefs[KEY_DEVICE_ID].orEmpty()
        val deviceLabel = prefs[KEY_DEVICE_LABEL]?.ifBlank { defaultDeviceLabel } ?: defaultDeviceLabel
        val scheduleMode = decodeScheduleMode(prefs[KEY_SYNC_SCHEDULE_MODE])
        val intervalMinutes = (
            prefs[KEY_SYNC_INTERVAL_MINUTES]
                ?: ((prefs[KEY_SYNC_INTERVAL_HOURS] ?: 1L) * 60L)
            ).coerceIn(
            SyncScheduleConfig.MIN_INTERVAL_MINUTES,
            SyncScheduleConfig.MAX_INTERVAL_MINUTES
        )
        val scheduledTimes = decodeScheduledTimes(prefs[KEY_SYNC_SCHEDULED_TIMES])

        return AppSettings(
            webhooks = webhooks,
            credentialsCorrupted = corrupted,
            deviceId = deviceId,
            deviceLabel = deviceLabel,
            autoSyncEnabled = prefs[KEY_AUTO_SYNC_ENABLED] ?: false,
            scheduleConfig = SyncScheduleConfig(
                mode = scheduleMode,
                intervalMinutes = intervalMinutes,
                scheduledTimes = scheduledTimes
            ),
            wifiOnly = prefs[KEY_WIFI_ONLY] ?: false,
            retainSentPayloads = prefs[KEY_RETAIN_SENT_PAYLOADS] ?: true,
            deliveryLogs = decodeDeliveryLogs(prefs[KEY_DELIVERY_LOGS])
        )
    }

    private fun decodeScheduleMode(raw: String?): SyncScheduleMode {
        if (raw.isNullOrBlank()) return SyncScheduleMode.INTERVAL
        return runCatching { SyncScheduleMode.valueOf(raw) }.getOrDefault(SyncScheduleMode.INTERVAL)
    }

    private fun decodeScheduledTimes(raw: String?): List<DailySyncTime> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            SyncScheduleConfig.normalizeDailyTimes(
                json.decodeFromString<List<DailySyncTime>>(raw)
            ).take(SyncScheduleConfig.MAX_DAILY_SYNC_TIMES)
        }.getOrDefault(emptyList())
    }

    private suspend fun clearUnreadableCredentials() {
        runCatching {
            dataStore.edit { mutablePrefs ->
                mutablePrefs.remove(KEY_ENCRYPTED_CREDENTIALS)
                mutablePrefs.remove(KEY_WEBHOOK_METADATA)
                mutablePrefs[KEY_CREDENTIALS_CORRUPTED] = true
            }
        }
    }

    private fun decodeDeliveryLogs(raw: String?): List<DeliveryLogEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<DeliveryLogEntry>>(raw).take(MAX_LOG_ENTRIES)
        }.getOrDefault(emptyList())
    }

    companion object {
        const val MAX_LOG_ENTRIES = 100

        private val KEY_ENCRYPTED_CREDENTIALS = stringPreferencesKey("encrypted_credentials")
        private val KEY_WEBHOOK_METADATA = stringPreferencesKey("webhook_metadata")
        private val KEY_CREDENTIALS_CORRUPTED = booleanPreferencesKey("credentials_corrupted")
        private val KEY_DEVICE_ID = stringPreferencesKey("device_id")
        private val KEY_DEVICE_LABEL = stringPreferencesKey("device_label")
        private val KEY_AUTO_SYNC_ENABLED = booleanPreferencesKey("auto_sync_enabled")
        private val KEY_SYNC_INTERVAL_HOURS = longPreferencesKey("sync_interval_hours")
        private val KEY_SYNC_SCHEDULE_MODE = stringPreferencesKey("sync_schedule_mode")
        private val KEY_SYNC_INTERVAL_MINUTES = longPreferencesKey("sync_interval_minutes")
        private val KEY_SYNC_SCHEDULED_TIMES = stringPreferencesKey("sync_scheduled_times")
        private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        private val KEY_RETAIN_SENT_PAYLOADS = booleanPreferencesKey("retain_sent_payloads")
        private val KEY_DELIVERY_LOGS = stringPreferencesKey("delivery_logs")
    }
}
