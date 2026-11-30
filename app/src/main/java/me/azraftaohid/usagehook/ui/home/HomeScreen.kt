package me.azraftaohid.usagehook.ui.home

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.ui.AppTab
import me.azraftaohid.usagehook.ui.formatDuration
import me.azraftaohid.usagehook.ui.formatNextScheduleTime
import me.azraftaohid.usagehook.ui.formatRelativeTime
import me.azraftaohid.usagehook.usage.AppUsageSummary
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.UsagePermissionHelper
import kotlin.math.roundToInt

private const val DEFAULT_VISIBLE_TOP_APPS = 8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (AppTab) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = {
                    Text(
                        text = stringResource(R.string.tab_home),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp + innerPadding.calculateStartPadding(layoutDirection),
                end = 16.dp + innerPadding.calculateEndPadding(layoutDirection),
                top = 8.dp + innerPadding.calculateTopPadding(),
                bottom = 24.dp + innerPadding.calculateBottomPadding()
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!uiState.hasUsagePermission) {
                item(key = "permission_banner") {
                    Box(modifier = Modifier.widthIn(max = 720.dp)) {
                        UsagePermissionBanner(
                            onOpenUsageAccess = {
                                UsagePermissionHelper.openUsageAccessSettings(context)
                            },
                            onOpenAppInfo = {
                                UsagePermissionHelper.openAppDetailsSettings(context)
                            }
                        )
                    }
                }
            }

            item(key = "quick_actions_schedule") {
                Box(modifier = Modifier.widthIn(max = 720.dp)) {
                    QuickActionsAndScheduleCard(
                        uiState = uiState,
                        onSyncAllNow = { viewModel.syncAllNow() },
                        onSelectTab = onSelectTab
                    )
                }
            }

            item(key = "recent_sync_history") {
                Box(modifier = Modifier.widthIn(max = 720.dp)) {
                    RecentSyncHistoryCard(
                        recentDeliveries = uiState.recentDeliveries,
                        onViewAllLogs = { onSelectTab(AppTab.LOGS) }
                    )
                }
            }

            item(key = "recent_daily_chart") {
                Box(modifier = Modifier.widthIn(max = 720.dp)) {
                    RecentDailyChartCard(
                        hasUsagePermission = uiState.hasUsagePermission,
                        isLoading = uiState.isLoadingUsage,
                        isUserLocked = uiState.isUserLocked,
                        errorMessage = uiState.usageErrorMessage,
                        snapshots = uiState.recentSnapshots
                    )
                }
            }

            item(key = "today_breakdown") {
                Box(modifier = Modifier.widthIn(max = 720.dp)) {
                    TodayUsageBreakdownCard(
                        hasUsagePermission = uiState.hasUsagePermission,
                        isLoading = uiState.isLoadingUsage,
                        isUserLocked = uiState.isUserLocked,
                        errorMessage = uiState.usageErrorMessage,
                        todaySnapshot = uiState.todaySnapshot
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsagePermissionBanner(
    onOpenUsageAccess: () -> Unit,
    onOpenAppInfo: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_permission_banner")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_warning),
                    contentDescription = stringResource(R.string.cd_warning_icon),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.home_permission_banner_title),
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Text(
                text = stringResource(R.string.home_permission_banner_body),
                style = MaterialTheme.typography.bodySmall
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.home_permission_sideload_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenUsageAccess,
                    modifier = Modifier.testTag("home_grant_usage_access_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_open_in_new),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.home_permission_grant_button))
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    OutlinedButton(
                        onClick = onOpenAppInfo,
                        modifier = Modifier.testTag("home_open_app_info_button")
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_settings),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.home_permission_app_info_button))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickActionsAndScheduleCard(
    uiState: HomeUiState,
    onSyncAllNow: () -> Unit,
    onSelectTab: (AppTab) -> Unit
) {
    HomeCardContainer(
        title = stringResource(R.string.home_sync_card_title),
        headerEnd = {
            Surface(
                shape = CircleShape,
                color = if (uiState.autoSyncEnabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (uiState.autoSyncEnabled) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            ) {
                Text(
                    text = if (uiState.autoSyncEnabled) {
                        stringResource(
                            R.string.home_schedule_enabled_badge,
                            uiState.syncInterval.label
                        )
                    } else {
                        stringResource(R.string.home_schedule_paused_badge)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        },
        modifier = Modifier.testTag("home_quick_actions_card")
    ) {
        Button(
            onClick = onSyncAllNow,
            enabled = uiState.canSyncAll,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("home_sync_all_button")
        ) {
            if (uiState.isAnySyncActive) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.action_syncing))
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_sync),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.action_sync_all_now))
            }
        }

        val disabledHint = when {
            uiState.credentialsCorrupted -> stringResource(R.string.home_sync_hint_corrupted)
            !uiState.hasUsagePermission -> stringResource(R.string.home_sync_hint_permission)
            uiState.totalWebhooksCount == 0 -> stringResource(R.string.home_sync_hint_no_webhooks)
            uiState.enabledWebhooksCount == 0 -> stringResource(
                R.string.home_sync_hint_no_enabled_webhooks
            )
            else -> null
        }

        if (disabledHint != null) {
            Text(
                text = disabledHint,
                style = MaterialTheme.typography.bodySmall,
                color = if (uiState.credentialsCorrupted) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AssistChip(
                onClick = { onSelectTab(AppTab.WEBHOOKS) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_webhook),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        stringResource(
                            R.string.home_quick_webhooks_count,
                            uiState.enabledWebhooksCount,
                            uiState.totalWebhooksCount
                        )
                    )
                },
                modifier = Modifier.testTag("home_quick_webhooks_chip")
            )

            AssistChip(
                onClick = { onSelectTab(AppTab.LOGS) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_logs),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        if (uiState.totalLogsCount > 0) {
                            stringResource(R.string.home_quick_logs_count, uiState.totalLogsCount)
                        } else {
                            stringResource(R.string.home_quick_logs)
                        }
                    )
                },
                modifier = Modifier.testTag("home_quick_logs_chip")
            )

            AssistChip(
                onClick = { onSelectTab(AppTab.SETTINGS) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_schedule),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = { Text(stringResource(R.string.home_quick_schedule)) },
                modifier = Modifier.testTag("home_quick_schedule_chip")
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val networkLabel = stringResource(
                if (uiState.wifiOnly) {
                    R.string.home_network_wifi_only
                } else {
                    R.string.home_network_any
                }
            )

            val scheduleLine = when {
                !uiState.autoSyncEnabled -> stringResource(R.string.status_next_paused)
                uiState.nextScheduledAtMs != null -> buildString {
                    append(
                        stringResource(
                            R.string.status_next_scheduled,
                            formatNextScheduleTime(uiState.nextScheduledAtMs)
                        )
                    )
                    append(" · ")
                    append(networkLabel)
                }
                else -> buildString {
                    append(stringResource(R.string.status_next_pending))
                    append(" · ")
                    append(networkLabel)
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_schedule),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = scheduleLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val lastSyncText = uiState.latestSyncAtMs?.let { ts ->
                stringResource(R.string.home_last_sync_format, formatRelativeTime(ts))
            } ?: stringResource(R.string.home_last_sync_never)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_history),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = lastSyncText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RecentSyncHistoryCard(
    recentDeliveries: List<DeliveryLogEntry>,
    onViewAllLogs: () -> Unit
) {
    HomeCardContainer(
        title = stringResource(R.string.home_recent_syncs_title),
        headerEnd = {
            TextButton(
                onClick = onViewAllLogs,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.testTag("home_view_all_logs_button")
            ) {
                Text(stringResource(R.string.home_view_all_logs))
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        },
        modifier = Modifier.testTag("home_recent_syncs_card")
    ) {
        if (recentDeliveries.isEmpty()) {
            Text(
                text = stringResource(R.string.home_recent_syncs_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                recentDeliveries.forEachIndexed { index, entry ->
                    RecentDeliveryRow(entry = entry)
                    if (index < recentDeliveries.lastIndex) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentDeliveryRow(entry: DeliveryLogEntry) {
    val (iconRes, iconTint, outcomeLabel) = when (entry.outcome) {
        DeliveryOutcome.SUCCESS -> Triple(
            R.drawable.ic_check_circle,
            MaterialTheme.colorScheme.primary,
            stringResource(R.string.logs_outcome_success)
        )
        DeliveryOutcome.RETRYABLE_FAILURE -> Triple(
            R.drawable.ic_warning,
            MaterialTheme.colorScheme.tertiary,
            stringResource(R.string.logs_outcome_retryable)
        )
        DeliveryOutcome.PERMANENT_FAILURE -> Triple(
            R.drawable.ic_error,
            MaterialTheme.colorScheme.error,
            stringResource(R.string.logs_outcome_permanent)
        )
        DeliveryOutcome.USER_LOCKED -> Triple(
            R.drawable.ic_lock,
            MaterialTheme.colorScheme.tertiary,
            stringResource(R.string.logs_outcome_user_locked)
        )
    }

    val displayName = entry.webhookName.ifBlank {
        stringResource(R.string.logs_all_webhooks_fallback)
    }
    val statusDetail = entry.httpCode?.let { code ->
        stringResource(R.string.logs_http_status, code)
    } ?: outcomeLabel

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = outcomeLabel,
            tint = iconTint,
            modifier = Modifier.size(18.dp)
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${entry.trigger.name} · $statusDetail",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Text(
            text = formatRelativeTime(entry.timestampMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun RecentDailyChartCard(
    hasUsagePermission: Boolean,
    isLoading: Boolean,
    isUserLocked: Boolean,
    errorMessage: String?,
    snapshots: List<DailyUsageSnapshot>
) {
    HomeCardContainer(
        title = stringResource(R.string.home_chart_title),
        headerEnd = if (snapshots.isNotEmpty()) {
            {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.home_chart_days_subtitle,
                            snapshots.size,
                            snapshots.size
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        } else {
            null
        },
        modifier = Modifier.testTag("home_daily_chart_card")
    ) {
        when {
            !hasUsagePermission -> {
                Text(
                    text = stringResource(R.string.home_chart_empty_permission),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            isLoading && snapshots.isEmpty() -> {
                LoadingUsageRow()
            }
            isUserLocked -> {
                Text(
                    text = stringResource(R.string.home_chart_empty_locked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            errorMessage != null && snapshots.isEmpty() -> {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            snapshots.isEmpty() -> {
                Text(
                    text = stringResource(R.string.home_chart_empty_no_data),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> {
                DailyUsageBarChart(snapshots = snapshots)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TodayUsageBreakdownCard(
    hasUsagePermission: Boolean,
    isLoading: Boolean,
    isUserLocked: Boolean,
    errorMessage: String?,
    todaySnapshot: DailyUsageSnapshot?
) {
    var showAllApps by rememberSaveable { mutableStateOf(false) }

    HomeCardContainer(
        title = stringResource(R.string.home_today_title),
        modifier = Modifier.testTag("home_today_breakdown_card")
    ) {
        when {
            !hasUsagePermission -> {
                Text(
                    text = stringResource(R.string.home_today_empty_permission),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            isLoading && todaySnapshot == null -> {
                LoadingUsageRow()
            }
            isUserLocked -> {
                Text(
                    text = stringResource(R.string.home_today_empty_locked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            errorMessage != null && todaySnapshot == null -> {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            todaySnapshot == null -> {
                Text(
                    text = stringResource(R.string.home_today_empty_no_apps),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = formatDuration(todaySnapshot.totalAppForegroundMs),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.home_today_total_label),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (todaySnapshot.screenOnCount > 0 || todaySnapshot.unlockCount > 0) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (todaySnapshot.screenOnCount > 0) {
                                StatPill(
                                    text = pluralStringResource(
                                        R.plurals.home_stat_screen_ons,
                                        todaySnapshot.screenOnCount,
                                        todaySnapshot.screenOnCount
                                    )
                                )
                            }
                            if (todaySnapshot.unlockCount > 0) {
                                StatPill(
                                    text = pluralStringResource(
                                        R.plurals.home_stat_unlocks,
                                        todaySnapshot.unlockCount,
                                        todaySnapshot.unlockCount
                                    )
                                )
                            }
                        }
                    }
                }

                if (todaySnapshot.apps.isEmpty()) {
                    Text(
                        text = stringResource(R.string.home_today_empty_no_apps),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    val maxAppMs = todaySnapshot.apps.first().foregroundMs.coerceAtLeast(1L)
                    val totalForegroundMs = todaySnapshot.totalAppForegroundMs.coerceAtLeast(1L)
                    val visibleApps = if (showAllApps) {
                        todaySnapshot.apps
                    } else {
                        todaySnapshot.apps.take(DEFAULT_VISIBLE_TOP_APPS)
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        visibleApps.forEach { app ->
                            AppUsageProgressRow(
                                app = app,
                                maxAppMs = maxAppMs,
                                totalForegroundMs = totalForegroundMs
                            )
                        }
                    }

                    if (todaySnapshot.apps.size > DEFAULT_VISIBLE_TOP_APPS) {
                        TextButton(
                            onClick = { showAllApps = !showAllApps },
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .testTag("home_toggle_all_apps_button")
                        ) {
                            Text(
                                text = if (showAllApps) {
                                    stringResource(R.string.home_today_show_less)
                                } else {
                                    stringResource(
                                        R.string.home_today_show_all,
                                        todaySnapshot.apps.size
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppUsageProgressRow(
    app: AppUsageSummary,
    maxAppMs: Long,
    totalForegroundMs: Long
) {
    val barFraction = (app.foregroundMs.toFloat() / maxAppMs.toFloat()).coerceIn(0.02f, 1f)
    val sharePercent = ((app.foregroundMs.toDouble() / totalForegroundMs.toDouble()) * 100.0)
        .roundToInt()
        .coerceIn(0, 100)
    val displayLabel = app.appName.ifBlank { app.packageName }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
            )
            Text(
                text = "${formatDuration(app.foregroundMs)} · ${
                    stringResource(R.string.home_today_percent_format, sharePercent)
                }",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }

        LinearProgressIndicator(
            progress = { barFraction },
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            strokeCap = StrokeCap.Round,
            drawStopIndicator = {},
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
        )
    }
}

@Composable
private fun StatPill(text: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun LoadingUsageRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(vertical = 8.dp)
    ) {
        CircularProgressIndicator(
            strokeWidth = 2.dp,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = stringResource(R.string.home_today_loading),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HomeCardContainer(
    title: String,
    modifier: Modifier = Modifier,
    headerEnd: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                headerEnd?.invoke()
            }
            content()
        }
    }
}
