package me.azraftaohid.usagehook.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.ui.formatChartDateLabel
import me.azraftaohid.usagehook.ui.formatDuration
import me.azraftaohid.usagehook.ui.formatShortDayOfWeek
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot

@Composable
fun DailyUsageBarChart(
    snapshots: List<DailyUsageSnapshot>,
    modifier: Modifier = Modifier
) {
    if (snapshots.isEmpty()) return

    val latestDate = snapshots.last().date
    var selectedDate by rememberSaveable(latestDate) { mutableStateOf(latestDate) }
    val selectedSnapshot = remember(snapshots, selectedDate) {
        snapshots.firstOrNull { it.date == selectedDate } ?: snapshots.last()
    }
    val peakMs = remember(snapshots) {
        snapshots.maxOf { it.totalAppForegroundMs }
    }
    val scaleMaxMs = remember(peakMs) {
        maxOf(peakMs, 60_000L)
    }

    val accessibilitySummary = remember(snapshots, selectedSnapshot) {
        val daySummaries = snapshots.joinToString(separator = ", ") { snap ->
            val label = if (!snap.isFinal) "Today" else formatShortDayOfWeek(snap.date)
            "$label ${formatDuration(snap.totalAppForegroundMs)}"
        }
        "Daily screen time chart. Selected ${
            formatChartDateLabel(selectedSnapshot.date, isToday = !selectedSnapshot.isFinal)
        }: ${formatDuration(selectedSnapshot.totalAppForegroundMs)}. $daySummaries"
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val todayUnselectedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
    val pastBarColor = MaterialTheme.colorScheme.secondaryContainer
    val selectedSlotColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
    val gridLineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val baselineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilitySummary
            }
            .testTag("daily_usage_bar_chart"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = formatChartDateLabel(
                        isoDate = selectedSnapshot.date,
                        isToday = !selectedSnapshot.isFinal
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatDuration(selectedSnapshot.totalAppForegroundMs),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
            }

            if (peakMs > 0L) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = stringResource(
                            R.string.home_chart_peak_format,
                            formatDuration(peakMs)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .pointerInput(snapshots) {
                    detectTapGestures { offset ->
                        if (size.width <= 0 || snapshots.isEmpty()) return@detectTapGestures
                        val slotWidth = size.width.toFloat() / snapshots.size.toFloat()
                        val tappedIndex = (offset.x / slotWidth)
                            .toInt()
                            .coerceIn(0, snapshots.lastIndex)
                        selectedDate = snapshots[tappedIndex].date
                    }
                }
        ) {
            val topPadding = 8.dp.toPx()
            val bottomPadding = 2.dp.toPx()
            val chartHeight = (size.height - topPadding - bottomPadding).coerceAtLeast(1f)
            val baselineY = size.height - bottomPadding
            val midY = topPadding + chartHeight * 0.5f

            val dashEffect = PathEffect.dashPathEffect(
                intervals = floatArrayOf(6.dp.toPx(), 6.dp.toPx()),
                phase = 0f
            )

            // Top (100%) and mid (50%) subtle dashed gridlines
            drawLine(
                color = gridLineColor,
                start = Offset(0f, topPadding),
                end = Offset(size.width, topPadding),
                strokeWidth = 1.dp.toPx(),
                pathEffect = dashEffect
            )
            drawLine(
                color = gridLineColor,
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = 1.dp.toPx(),
                pathEffect = dashEffect
            )
            // Baseline (0%)
            drawLine(
                color = baselineColor,
                start = Offset(0f, baselineY),
                end = Offset(size.width, baselineY),
                strokeWidth = 1.dp.toPx()
            )

            val slotWidth = size.width / snapshots.size.toFloat()
            val barWidth = (slotWidth * 0.48f).coerceIn(14.dp.toPx(), 34.dp.toPx())
            val topCornerRadius = (barWidth * 0.35f).coerceAtMost(10.dp.toPx())
            val bottomCornerRadius = 2.dp.toPx()
            val minNonZeroBarHeight = 6.dp.toPx()
            val zeroStubHeight = 3.dp.toPx()
            val highlightPadding = 4.dp.toPx()

            snapshots.forEachIndexed { index, snapshot ->
                val slotStartX = index * slotWidth
                val barLeft = slotStartX + (slotWidth - barWidth) / 2f
                val isSelected = snapshot.date == selectedSnapshot.date
                val isToday = !snapshot.isFinal

                if (isSelected) {
                    drawRoundRect(
                        color = selectedSlotColor,
                        topLeft = Offset(
                            x = (barLeft - highlightPadding).coerceAtLeast(slotStartX),
                            y = topPadding - 4.dp.toPx()
                        ),
                        size = Size(
                            width = (barWidth + highlightPadding * 2f).coerceAtMost(slotWidth),
                            height = chartHeight + 4.dp.toPx()
                        ),
                        cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx())
                    )
                }

                val fraction = (snapshot.totalAppForegroundMs.toFloat() / scaleMaxMs.toFloat())
                    .coerceIn(0f, 1f)
                val barHeight = when {
                    snapshot.totalAppForegroundMs <= 0L -> zeroStubHeight
                    else -> (fraction * chartHeight).coerceAtLeast(minNonZeroBarHeight)
                }
                val barTop = (baselineY - barHeight).coerceAtLeast(topPadding)

                val barColor = when {
                    isSelected -> primaryColor
                    isToday -> todayUnselectedColor
                    else -> pastBarColor
                }

                val effectiveTopRadius = minOf(topCornerRadius, barHeight / 2f)
                val effectiveBottomRadius = minOf(bottomCornerRadius, barHeight / 2f)
                val barPath = Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = Rect(
                                left = barLeft,
                                top = barTop,
                                right = barLeft + barWidth,
                                bottom = baselineY
                            ),
                            topLeft = CornerRadius(effectiveTopRadius, effectiveTopRadius),
                            topRight = CornerRadius(effectiveTopRadius, effectiveTopRadius),
                            bottomRight = CornerRadius(effectiveBottomRadius, effectiveBottomRadius),
                            bottomLeft = CornerRadius(effectiveBottomRadius, effectiveBottomRadius)
                        )
                    )
                }

                drawPath(path = barPath, color = barColor)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            snapshots.forEach { snapshot ->
                val isSelected = snapshot.date == selectedSnapshot.date
                val isToday = !snapshot.isFinal
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = formatShortDayOfWeek(snapshot.date),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSelected || isToday) {
                            FontWeight.SemiBold
                        } else {
                            FontWeight.Normal
                        },
                        color = when {
                            isSelected -> MaterialTheme.colorScheme.primary
                            isToday -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                    Box(modifier = Modifier.height(5.dp), contentAlignment = Alignment.Center) {
                        if (isToday) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(4.dp)
                            ) {}
                        }
                    }
                }
            }
        }
    }
}
