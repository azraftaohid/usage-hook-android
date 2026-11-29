package me.azraftaohid.usagehook

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import me.azraftaohid.usagehook.ui.MainViewModel
import me.azraftaohid.usagehook.ui.UsageHookScreen
import me.azraftaohid.usagehook.ui.theme.UsageHookTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as UsageHookApp
        MainViewModel.provideFactory(applicationContext, app.container)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            UsageHookTheme {
                UsageHookScreen(viewModel = viewModel)
            }
        }
    }
}
