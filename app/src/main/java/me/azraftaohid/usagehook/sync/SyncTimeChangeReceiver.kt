package me.azraftaohid.usagehook.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch
import me.azraftaohid.usagehook.UsageHookApp

class SyncTimeChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_TIME_CHANGED && action != Intent.ACTION_TIMEZONE_CHANGED) {
            return
        }
        val app = context.applicationContext as? UsageHookApp ?: return
        val pendingResult = goAsync()
        app.container.applicationScope.launch {
            try {
                runCatching {
                    val settings = app.container.settingsRepository.getCurrentSettings()
                    app.container.syncScheduler.rescheduleOnTimeChange(settings)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
