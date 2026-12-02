package me.azraftaohid.usagehook

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import me.azraftaohid.usagehook.data.AndroidKeystoreCipher
import me.azraftaohid.usagehook.data.CredentialCipher
import me.azraftaohid.usagehook.data.FilePayloadStore
import me.azraftaohid.usagehook.data.PayloadStore
import me.azraftaohid.usagehook.data.SettingsRepository
import me.azraftaohid.usagehook.sync.SyncCoordinator
import me.azraftaohid.usagehook.sync.SyncScheduler
import me.azraftaohid.usagehook.sync.WebhookClient
import me.azraftaohid.usagehook.usage.AppMetadataResolver
import me.azraftaohid.usagehook.usage.UsageStatsReader

class AppContainer(context: Context) {

    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    val credentialCipher: CredentialCipher = AndroidKeystoreCipher()

    val payloadStore: PayloadStore = FilePayloadStore(context.applicationContext)

    val settingsRepository: SettingsRepository = SettingsRepository(
        context = context,
        cipher = credentialCipher,
        json = json,
        payloadStore = payloadStore
    )

    val appMetadataResolver: AppMetadataResolver = AppMetadataResolver(context)

    val usageStatsReader: UsageStatsReader = UsageStatsReader(
        context = context,
        appMetadataResolver = appMetadataResolver
    )

    val webhookClient: WebhookClient = WebhookClient()

    val syncCoordinator: SyncCoordinator = SyncCoordinator(
        settingsRepository = settingsRepository,
        usageStatsReader = usageStatsReader,
        webhookClient = webhookClient,
        json = json
    )

    val syncScheduler: SyncScheduler = SyncScheduler(context)
}

class UsageHookApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.applicationScope.launch {
            runCatching {
                val settings = container.settingsRepository.getCurrentSettings()
                container.syncScheduler.reconcileOnStartup(settings)
            }
        }
    }
}
