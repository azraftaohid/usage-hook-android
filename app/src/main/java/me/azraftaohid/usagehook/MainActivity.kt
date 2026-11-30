package me.azraftaohid.usagehook

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import me.azraftaohid.usagehook.ui.UsageHookAppShell
import me.azraftaohid.usagehook.ui.theme.UsageHookTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        val appContainer = (application as UsageHookApp).container
        setContent {
            UsageHookTheme {
                UsageHookAppShell(container = appContainer)
            }
        }
    }
}
