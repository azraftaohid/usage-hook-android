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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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

    suspend fun saveWebhookUrl(url: String)

    suspend fun saveHeaders(headers: List<CustomHeader>)

    suspend fun resetCorruptedCredentials()

    suspend fun setDeviceLabel(label: String)

    suspend fun setAllowInsecureHttp(enabled: Boolean)

    suspend fun setAutoSyncEnabled(enabled: Boolean)

    suspend fun setSyncInterval(interval: SyncInterval)

    suspend fun setWifiOnly(enabled: Boolean)

    suspend fun recordSyncOutcome(
        entry: DeliveryLogEntry,
        newLastFinalizedDate: String? = null,
        syncedAtMs: Long? = null
    )

    suspend fun clearDeliveryLogs()
}

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val cipher: CredentialCipher,
    private val json: Json,
    private val defaultDeviceLabel: String = Build.MODEL.orEmpty().ifBlank { "Android Device" }
) : SettingsStore {
    constructor(
        context: Context,
        cipher: CredentialCipher,
        json: Json
    ) : this(
        dataStore = context.applicationContext.usageHookDataStore,
        cipher = cipher,
        json = json
    )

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
     * Encrypts and stores the updated webhook URL inside the single credentials blob.
     * When the URL differs from the previously stored URL, atomically resets lastFinalizedDate = null
     * in the same DataStore edit transaction.
     */
    override suspend fun saveWebhookUrl(url: String) {
        val trimmed = url.trim()
        dataStore.edit { prefs ->
            val currentCredentials = decodeCredentialsOrEmpty(prefs[KEY_ENCRYPTED_CREDENTIALS])
            val urlChanged = currentCredentials.webhookUrl != trimmed
            val updated = currentCredentials.copy(webhookUrl = trimmed)
            writeEncryptedCredentials(prefs, updated)
            prefs[KEY_CREDENTIALS_CORRUPTED] = false
            if (urlChanged) {
                prefs.remove(KEY_LAST_FINALIZED_DATE)
            }
        }
    }

    override suspend fun saveHeaders(headers: List<CustomHeader>) {
        val sanitized = headers
            .take(UrlValidator.MAX_CUSTOM_HEADERS)
            .map { CustomHeader(name = it.name.trim(), value = it.value.trim()) }
        dataStore.edit { prefs ->
            val currentCredentials = decodeCredentialsOrEmpty(prefs[KEY_ENCRYPTED_CREDENTIALS])
            val updated = currentCredentials.copy(headers = sanitized)
            writeEncryptedCredentials(prefs, updated)
            prefs[KEY_CREDENTIALS_CORRUPTED] = false
        }
    }

    override suspend fun resetCorruptedCredentials() {
        cipher.resetKey()
        dataStore.edit { prefs ->
            prefs.remove(KEY_ENCRYPTED_CREDENTIALS)
            prefs[KEY_CREDENTIALS_CORRUPTED] = false
        }
    }

    override suspend fun setDeviceLabel(label: String) {
        val cleaned = label.trim().ifBlank { defaultDeviceLabel }
        dataStore.edit { prefs ->
            prefs[KEY_DEVICE_LABEL] = cleaned
        }
    }

    override suspend fun setAllowInsecureHttp(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_ALLOW_INSECURE_HTTP] = enabled
        }
    }

    override suspend fun setAutoSyncEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_SYNC_ENABLED] = enabled
        }
    }

    override suspend fun setSyncInterval(interval: SyncInterval) {
        dataStore.edit { prefs ->
            prefs[KEY_SYNC_INTERVAL_HOURS] = interval.hours
        }
    }

    override suspend fun setWifiOnly(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_WIFI_ONLY] = enabled
        }
    }

    override suspend fun recordSyncOutcome(
        entry: DeliveryLogEntry,
        newLastFinalizedDate: String?,
        syncedAtMs: Long?
    ) {
        dataStore.edit { prefs ->
            val existingLogs = decodeDeliveryLogs(prefs[KEY_DELIVERY_LOGS])
            val updatedLogs = (listOf(entry) + existingLogs).take(MAX_LOG_ENTRIES)
            prefs[KEY_DELIVERY_LOGS] = json.encodeToString(updatedLogs)

            if (newLastFinalizedDate != null) {
                val currentWatermark = prefs[KEY_LAST_FINALIZED_DATE]
                if (currentWatermark == null || newLastFinalizedDate > currentWatermark) {
                    prefs[KEY_LAST_FINALIZED_DATE] = newLastFinalizedDate
                }
            }
            if (syncedAtMs != null) {
                prefs[KEY_LAST_SYNCED_AT_MS] = syncedAtMs
            }
        }
    }

    override suspend fun clearDeliveryLogs() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_DELIVERY_LOGS)
        }
    }

    private fun writeEncryptedCredentials(
        prefs: MutablePreferences,
        credentials: WebhookCredentials
    ) {
        val plaintext = json.encodeToString(credentials)
        prefs[KEY_ENCRYPTED_CREDENTIALS] = cipher.encrypt(plaintext)
    }

    private fun decodeCredentialsOrEmpty(encrypted: String?): WebhookCredentials {
        if (encrypted.isNullOrBlank()) return WebhookCredentials()
        return try {
            val plaintext = cipher.decrypt(encrypted)
            json.decodeFromString<WebhookCredentials>(plaintext)
        } catch (_: GeneralSecurityException) {
            WebhookCredentials()
        } catch (_: SerializationException) {
            WebhookCredentials()
        } catch (_: IllegalArgumentException) {
            WebhookCredentials()
        }
    }

    private suspend fun mapPreferencesToSettingsAndRecoverIfNeeded(prefs: Preferences): AppSettings {
        val encrypted = prefs[KEY_ENCRYPTED_CREDENTIALS]
        var credentials = WebhookCredentials()
        var corrupted = prefs[KEY_CREDENTIALS_CORRUPTED] ?: false

        if (!encrypted.isNullOrBlank()) {
            try {
                val plaintext = cipher.decrypt(encrypted)
                credentials = json.decodeFromString<WebhookCredentials>(plaintext)
                corrupted = false
            } catch (_: GeneralSecurityException) {
                corrupted = true
                clearOnlyUnreadableCredentialsKey()
            } catch (_: SerializationException) {
                corrupted = true
                clearOnlyUnreadableCredentialsKey()
            } catch (_: IllegalArgumentException) {
                corrupted = true
                clearOnlyUnreadableCredentialsKey()
            }
        }

        val deviceId = prefs[KEY_DEVICE_ID].orEmpty()
        val deviceLabel = prefs[KEY_DEVICE_LABEL]?.ifBlank { defaultDeviceLabel } ?: defaultDeviceLabel
        val intervalHours = prefs[KEY_SYNC_INTERVAL_HOURS] ?: SyncInterval.DEFAULT.hours

        return AppSettings(
            credentials = credentials,
            credentialsCorrupted = corrupted,
            deviceId = deviceId,
            deviceLabel = deviceLabel,
            allowInsecureHttp = prefs[KEY_ALLOW_INSECURE_HTTP] ?: false,
            autoSyncEnabled = prefs[KEY_AUTO_SYNC_ENABLED] ?: false,
            syncInterval = SyncInterval.fromHours(intervalHours),
            wifiOnly = prefs[KEY_WIFI_ONLY] ?: false,
            lastFinalizedDate = prefs[KEY_LAST_FINALIZED_DATE],
            lastSyncedAtMs = prefs[KEY_LAST_SYNCED_AT_MS],
            deliveryLogs = decodeDeliveryLogs(prefs[KEY_DELIVERY_LOGS])
        )
    }

    private suspend fun clearOnlyUnreadableCredentialsKey() {
        runCatching {
            dataStore.edit { mutablePrefs ->
                mutablePrefs.remove(KEY_ENCRYPTED_CREDENTIALS)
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
        const val MAX_LOG_ENTRIES = 20

        private val KEY_ENCRYPTED_CREDENTIALS = stringPreferencesKey("encrypted_credentials")
        private val KEY_CREDENTIALS_CORRUPTED = booleanPreferencesKey("credentials_corrupted")
        private val KEY_DEVICE_ID = stringPreferencesKey("device_id")
        private val KEY_DEVICE_LABEL = stringPreferencesKey("device_label")
        private val KEY_ALLOW_INSECURE_HTTP = booleanPreferencesKey("allow_insecure_http")
        private val KEY_AUTO_SYNC_ENABLED = booleanPreferencesKey("auto_sync_enabled")
        private val KEY_SYNC_INTERVAL_HOURS = longPreferencesKey("sync_interval_hours")
        private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        private val KEY_LAST_FINALIZED_DATE = stringPreferencesKey("last_finalized_date")
        private val KEY_LAST_SYNCED_AT_MS = longPreferencesKey("last_synced_at_ms")
        private val KEY_DELIVERY_LOGS = stringPreferencesKey("delivery_logs")
    }
}
