package me.azraftaohid.usagehook.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.azraftaohid.usagehook.AppContainer
import me.azraftaohid.usagehook.ui.home.HomeScreen
import me.azraftaohid.usagehook.ui.home.HomeViewModel
import me.azraftaohid.usagehook.ui.logs.LogsScreen
import me.azraftaohid.usagehook.ui.logs.LogsViewModel
import me.azraftaohid.usagehook.ui.settings.SettingsScreen
import me.azraftaohid.usagehook.ui.settings.SettingsViewModel
import me.azraftaohid.usagehook.ui.webhooks.WebhooksScreen
import me.azraftaohid.usagehook.ui.webhooks.WebhooksViewModel

@Composable
fun UsageHookAppShell(
    container: AppContainer
) {
    var selectedTab by rememberSaveable { mutableStateOf(AppTab.HOME) }
    var pendingOpenAddWebhook by rememberSaveable { mutableStateOf(false) }
    val backDestination = backDestinationForTab(selectedTab)
    BackHandler(enabled = backDestination != null) {
        pendingOpenAddWebhook = false
        selectedTab = backDestination ?: AppTab.HOME
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val appContext = LocalContext.current.applicationContext

    val homeViewModel: HomeViewModel = viewModel(
        factory = remember(container) {
            HomeViewModel.provideFactory(appContext, container)
        }
    )
    val webhooksViewModel: WebhooksViewModel = viewModel(
        factory = remember(container) {
            WebhooksViewModel.provideFactory(appContext, container)
        }
    )
    val logsViewModel: LogsViewModel = viewModel(
        factory = remember(container) {
            LogsViewModel.provideFactory(container)
        }
    )
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = remember(container) {
            SettingsViewModel.provideFactory(appContext, container)
        }
    )

    val homeUiState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val webhooksUiState by webhooksViewModel.uiState.collectAsStateWithLifecycle()
    val logsUiState by logsViewModel.uiState.collectAsStateWithLifecycle()
    val settingsUiState by settingsViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(homeUiState.snackbarMessage) {
        val message = homeUiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(message)
        homeViewModel.consumeSnackbar()
    }

    LaunchedEffect(webhooksUiState.snackbarMessage) {
        val message = webhooksUiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(message)
        webhooksViewModel.consumeSnackbar()
    }

    LaunchedEffect(logsUiState.snackbarMessage) {
        val message = logsUiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(message)
        logsViewModel.consumeSnackbar()
    }

    LaunchedEffect(settingsUiState.snackbarMessage) {
        val message = settingsUiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(message)
        settingsViewModel.consumeSnackbar()
    }

    NavigationSuiteScaffold(
        navigationItems = {
            AppTab.entries.forEach { tab ->
                NavigationSuiteItem(
                    selected = selectedTab == tab,
                    onClick = {
                        if (tab != AppTab.WEBHOOKS) {
                            pendingOpenAddWebhook = false
                        }
                        selectedTab = tab
                    },
                    icon = {
                        Icon(
                            painter = painterResource(tab.iconRes),
                            contentDescription = stringResource(tab.labelRes)
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(tab.labelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) {
        val onSelectTab: (AppTab) -> Unit = { selectedTab = it }
        when (selectedTab) {
            AppTab.HOME -> HomeScreen(
                viewModel = homeViewModel,
                snackbarHostState = snackbarHostState,
                onSelectTab = onSelectTab,
                onAddWebhook = {
                    pendingOpenAddWebhook = true
                    selectedTab = AppTab.WEBHOOKS
                }
            )
            AppTab.WEBHOOKS -> WebhooksScreen(
                viewModel = webhooksViewModel,
                snackbarHostState = snackbarHostState,
                openAddEditorOnEntry = pendingOpenAddWebhook,
                onAddEditorRequestConsumed = { pendingOpenAddWebhook = false }
            )
            AppTab.LOGS -> LogsScreen(
                viewModel = logsViewModel,
                snackbarHostState = snackbarHostState,
                onSelectTab = onSelectTab
            )
            AppTab.SETTINGS -> SettingsScreen(
                viewModel = settingsViewModel,
                snackbarHostState = snackbarHostState,
                onSelectTab = onSelectTab
            )
        }
    }
}

internal fun backDestinationForTab(currentTab: AppTab): AppTab? {
    return if (currentTab == AppTab.HOME) null else AppTab.HOME
}
