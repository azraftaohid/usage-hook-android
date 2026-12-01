package me.azraftaohid.usagehook.usage

/**
 * Pure Kotlin aggregator with ZERO android.* imports.
 * Replays raw usage events over half-open DST-safe windows [windowStartMs, windowEndMs).
 */
object UsageEventAggregator {

    const val MIN_FOREGROUND_NOISE_MS = 1_000L

    internal val ALWAYS_EXCLUDED_PACKAGES = setOf(
        "android",
        "com.android.systemui"
    )

    private sealed interface ActivityKey {
        data class ByInstanceId(val instanceId: Int) : ActivityKey
        data class ByClassName(val className: String) : ActivityKey
    }

    private fun activityKey(event: RawUsageEvent): ActivityKey {
        return if (event.instanceId != 0) {
            ActivityKey.ByInstanceId(event.instanceId)
        } else {
            ActivityKey.ByClassName(event.className.orEmpty())
        }
    }

    fun aggregate(
        events: List<RawUsageEvent>,
        date: String,
        timezone: String,
        windowStartMs: Long,
        windowEndMs: Long,
        isFinal: Boolean,
        defaultHomeLauncherPackage: String? = null,
        metadataProvider: (String) -> ResolvedAppMetadata = { pkg ->
            ResolvedAppMetadata(appName = pkg, isLaunchable = false)
        }
    ): DailyUsageSnapshot {
        return aggregateWindows(
            events = events,
            windows = listOf(
                AggregationWindow(
                    date = date,
                    timezone = timezone,
                    windowStartMs = windowStartMs,
                    windowEndMs = windowEndMs,
                    isFinal = isFinal
                )
            ),
            defaultHomeLauncherPackage = defaultHomeLauncherPackage,
            metadataProvider = metadataProvider
        ).single()
    }

    /**
     * Aggregates chronological, non-overlapping [windows] in a single pass over [events],
     * carrying open activity and screen-on sessions seamlessly across contiguous day boundaries
     * while clamping all credited durations strictly to each window's `[windowStartMs, windowEndMs)`.
     */
    fun aggregateWindows(
        events: List<RawUsageEvent>,
        windows: List<AggregationWindow>,
        defaultHomeLauncherPackage: String? = null,
        metadataProvider: (String) -> ResolvedAppMetadata = { pkg ->
            ResolvedAppMetadata(appName = pkg, isLaunchable = false)
        }
    ): List<DailyUsageSnapshot> {
        if (windows.isEmpty()) return emptyList()

        val excludedPackages = buildSet {
            addAll(ALWAYS_EXCLUDED_PACKAGES)
            if (!defaultHomeLauncherPackage.isNullOrBlank()) {
                add(defaultHomeLauncherPackage)
            }
        }

        // Kotlin's sortedBy delegates to TimSort, which is stable for equal timestamps.
        val sortedEvents = events.sortedBy { it.timestampMs }
        var eventIndex = 0
        val eventCount = sortedEvents.size

        val openActivities = LinkedHashMap<String, MutableSet<ActivityKey>>()
        val packageSessionStart = LinkedHashMap<String, Long>()
        var screenInteractiveStart: Long? = null
        var previousValidWindowEndMs = Long.MIN_VALUE

        val snapshots = ArrayList<DailyUsageSnapshot>(windows.size)

        for (window in windows) {
            val windowStartMs = window.windowStartMs
            val windowEndMs = window.windowEndMs

            if (windowEndMs <= windowStartMs) {
                snapshots.add(
                    DailyUsageSnapshot(
                        date = window.date,
                        timezone = window.timezone,
                        windowStartMs = windowStartMs,
                        windowEndMs = windowEndMs,
                        isFinal = window.isFinal,
                        totalScreenOnMs = 0L,
                        totalAppForegroundMs = 0L,
                        screenOnCount = 0,
                        unlockCount = 0,
                        hadObservedData = false,
                        apps = emptyList()
                    )
                )
                continue
            }

            require(windowStartMs >= previousValidWindowEndMs) {
                "Aggregation windows must be chronologically ordered and non-overlapping."
            }
            previousValidWindowEndMs = windowEndMs

            val foregroundByPackage = LinkedHashMap<String, Long>()
            val launchCountByPackage = LinkedHashMap<String, Int>()
            val lastUsedByPackage = LinkedHashMap<String, Long>()
            var totalScreenOnMs = 0L
            var screenOnCount = 0
            var unlockCount = 0
            var hadObservedData = false

            fun creditPackageInterval(pkg: String, rawStartMs: Long, rawEndMs: Long) {
                if (pkg.isBlank() || pkg in excludedPackages) return
                val clampedStart = maxOf(rawStartMs, windowStartMs)
                val clampedEnd = minOf(rawEndMs, windowEndMs)
                val delta = maxOf(0L, clampedEnd - clampedStart)
                if (delta > 0L) {
                    foregroundByPackage[pkg] = (foregroundByPackage[pkg] ?: 0L) + delta
                    val prevLast = lastUsedByPackage[pkg] ?: 0L
                    if (clampedEnd > prevLast) {
                        lastUsedByPackage[pkg] = clampedEnd
                    }
                }
            }

            fun closePackageSession(pkg: String, endMs: Long, creditCurrentWindow: Boolean) {
                val rawStartMs = packageSessionStart.remove(pkg) ?: return
                if (creditCurrentWindow) {
                    creditPackageInterval(pkg, rawStartMs, endMs)
                }
            }

            fun closeAllOtherPackages(exceptPkg: String, endMs: Long, creditCurrentWindow: Boolean) {
                val otherPackages = openActivities.keys.filter { it != exceptPkg }
                for (otherPkg in otherPackages) {
                    openActivities.remove(otherPkg)
                    closePackageSession(otherPkg, endMs, creditCurrentWindow)
                }
            }

            fun closeAllAppSessions(endMs: Long, creditCurrentWindow: Boolean) {
                val activePackages = openActivities.keys.toList()
                for (pkg in activePackages) {
                    openActivities.remove(pkg)
                    closePackageSession(pkg, endMs, creditCurrentWindow)
                }
                if (packageSessionStart.isNotEmpty()) {
                    val remaining = packageSessionStart.keys.toList()
                    for (pkg in remaining) {
                        closePackageSession(pkg, endMs, creditCurrentWindow)
                    }
                }
            }

            fun closeScreenInteractive(endMs: Long, creditCurrentWindow: Boolean) {
                val rawStartMs = screenInteractiveStart ?: return
                screenInteractiveStart = null
                if (creditCurrentWindow) {
                    val clampedStart = maxOf(rawStartMs, windowStartMs)
                    val clampedEnd = minOf(endMs, windowEndMs)
                    val delta = maxOf(0L, clampedEnd - clampedStart)
                    if (delta > 0L) {
                        totalScreenOnMs += delta
                    }
                }
            }

            fun applyEvent(event: RawUsageEvent, inWindow: Boolean) {
                val ts = event.timestampMs
                val pkg = event.packageName

                when (event.type) {
                    UsageEventType.ACTIVITY_RESUMED -> {
                        // Flush/close all OTHER open packages to handle OEMs dropping ACTIVITY_PAUSED.
                        closeAllOtherPackages(pkg, ts, creditCurrentWindow = inWindow)
                        if (pkg.isNotBlank()) {
                            val activities = openActivities.getOrPut(pkg) { mutableSetOf() }
                            if (activities.isEmpty()) {
                                packageSessionStart[pkg] = ts
                                if (inWindow && pkg !in excludedPackages) {
                                    launchCountByPackage[pkg] = (launchCountByPackage[pkg] ?: 0) + 1
                                }
                            }
                            activities.add(activityKey(event))
                        }
                    }

                    UsageEventType.ACTIVITY_PAUSED,
                    UsageEventType.ACTIVITY_STOPPED -> {
                        val activities = openActivities[pkg]
                        if (activities != null) {
                            activities.remove(activityKey(event))
                            if (activities.isEmpty()) {
                                openActivities.remove(pkg)
                                closePackageSession(pkg, ts, creditCurrentWindow = inWindow)
                            }
                        }
                    }

                    UsageEventType.SCREEN_NON_INTERACTIVE,
                    UsageEventType.KEYGUARD_SHOWN,
                    UsageEventType.DEVICE_SHUTDOWN -> {
                        closeAllAppSessions(ts, creditCurrentWindow = inWindow)
                        closeScreenInteractive(ts, creditCurrentWindow = inWindow)
                    }

                    UsageEventType.DEVICE_STARTUP -> {
                        // Hard reboot/crash without DEVICE_SHUTDOWN: clear state without crediting elapsed time.
                        openActivities.clear()
                        packageSessionStart.clear()
                        screenInteractiveStart = null
                    }

                    UsageEventType.SCREEN_INTERACTIVE -> {
                        if (screenInteractiveStart == null) {
                            screenInteractiveStart = ts
                        }
                        if (inWindow) {
                            screenOnCount += 1
                        }
                    }

                    UsageEventType.KEYGUARD_HIDDEN -> {
                        if (inWindow) {
                            unlockCount += 1
                        }
                    }

                    UsageEventType.OTHER -> Unit
                }
            }

            // Advance through pre-window lookback / inter-window events to seed open state at windowStartMs.
            while (eventIndex < eventCount && sortedEvents[eventIndex].timestampMs < windowStartMs) {
                applyEvent(sortedEvents[eventIndex], inWindow = false)
                eventIndex++
            }

            if (openActivities.isNotEmpty() || screenInteractiveStart != null) {
                hadObservedData = true
            }

            // Half-open window [windowStartMs, windowEndMs): events at or after windowEndMs
            // belong to the next window.
            while (eventIndex < eventCount && sortedEvents[eventIndex].timestampMs < windowEndMs) {
                hadObservedData = true
                applyEvent(sortedEvents[eventIndex], inWindow = true)
                eventIndex++
            }

            // Checkpoint remaining open sessions at windowEndMs and carry open state into subsequent windows.
            for (pkg in packageSessionStart.keys.toList()) {
                val rawStartMs = packageSessionStart[pkg] ?: continue
                creditPackageInterval(pkg, rawStartMs, windowEndMs)
                packageSessionStart[pkg] = windowEndMs
            }
            screenInteractiveStart?.let { rawStartMs ->
                val clampedStart = maxOf(rawStartMs, windowStartMs)
                val delta = maxOf(0L, windowEndMs - clampedStart)
                if (delta > 0L) {
                    totalScreenOnMs += delta
                }
                screenInteractiveStart = windowEndMs
            }

            val apps = foregroundByPackage.entries
                .asSequence()
                .filter { (pkg, foregroundMs) ->
                    pkg !in excludedPackages && foregroundMs >= MIN_FOREGROUND_NOISE_MS
                }
                .map { (pkg, foregroundMs) ->
                    val metadata = metadataProvider(pkg)
                    AppUsageSummary(
                        packageName = pkg,
                        appName = metadata.appName.ifBlank { pkg },
                        foregroundMs = foregroundMs,
                        launchCount = launchCountByPackage[pkg] ?: 0,
                        lastUsedMs = lastUsedByPackage[pkg] ?: windowEndMs,
                        isLaunchable = metadata.isLaunchable
                    )
                }
                .sortedWith(
                    compareByDescending<AppUsageSummary> { it.foregroundMs }
                        .thenBy { it.packageName }
                )
                .toList()

            val totalAppForegroundMs = apps.sumOf { it.foregroundMs }

            snapshots.add(
                DailyUsageSnapshot(
                    date = window.date,
                    timezone = window.timezone,
                    windowStartMs = windowStartMs,
                    windowEndMs = windowEndMs,
                    isFinal = window.isFinal,
                    totalScreenOnMs = totalScreenOnMs,
                    totalAppForegroundMs = totalAppForegroundMs,
                    screenOnCount = screenOnCount,
                    unlockCount = unlockCount,
                    hadObservedData = hadObservedData,
                    apps = apps
                )
            )
        }

        return snapshots
    }
}
