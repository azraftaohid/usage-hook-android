package me.azraftaohid.usagehook.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import me.azraftaohid.usagehook.R

enum class AppTab(
    @param:StringRes val labelRes: Int,
    @param:DrawableRes val iconRes: Int
) {
    HOME(labelRes = R.string.tab_home, iconRes = R.drawable.ic_home),
    WEBHOOKS(labelRes = R.string.tab_webhooks, iconRes = R.drawable.ic_webhook),
    LOGS(labelRes = R.string.tab_logs, iconRes = R.drawable.ic_logs),
    SETTINGS(labelRes = R.string.tab_settings, iconRes = R.drawable.ic_settings)
}
