package me.azraftaohid.usagehook.usage

/**
 * Pure Kotlin aggregator with ZERO android.* imports.
 * Replays raw usage events over half-open DST-safe windows [windowStartMs, windowEndMs).
 */
object UsageEventAggregator {

    const val MIN_FOREGROUND_NOISE_MS = 1_000L

    private val ALWAYS_EXCLUDED_PACKAGES = setOf(
        "android",
        "com.android.systemui"
    )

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
        if (windowEndMs <= windowStartMs) {
            return DailyUsageSnapshot(
                date = date,
                timezone = timezone,
                windowStartMs = windowStartMs,
                windowEndMs = windowEndMs,
                isFinal = isFinal,
                totalScreenOnMs = 0L,
                totalAppForegroundMs = 0L,
                screenOnCount = 0,
                unlockCount = 0,
                hadObservedData = false,
                apps = emptyList()
            )
        }

        val excludedPackages = buildSet {
            addAll(ALWAYS_EXCLUDED_PACKAGES)
            if (!defaultHomeLauncherPackage.isNullOrBlank()) {
                add(defaultHomeLauncherPackage)
            }
        }

        // Kotlin's sortedBy delegates to TimSort, which is stable for equal timestamps.
        val sortedEvents = events.sortedBy { it.timestampMs }

        val openActivities = LinkedHashMap<String, MutableSet<String>>()
        val packageSessionStart = LinkedHashMap<String, Long>()
        val foregroundByPackage = LinkedHashMap<String, Long>()
        val launchCountByPackage = LinkedHashMap<String, Int>()
        val lastUsedByPackage = LinkedHashMap<String, Long>()

        var screenInteractiveStart: Long? = null
        var totalScreenOnMs = 0L
        var screenOnCount = 0
        var unlockCount = 0
        var hadObservedData = false
        var checkedCarryAcrossStart = false

        fun creditPackageSession(pkg: String, rawEndMs: Long) {
            val rawStartMs = packageSessionStart.remove(pkg) ?: return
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

        fun closeAllOtherPackages(exceptPkg: String, endMs: Long) {
            val otherPackages = openActivities.keys.filter { it != exceptPkg }
            for (otherPkg in otherPackages) {
                openActivities.remove(otherPkg)
                creditPackageSession(otherPkg, endMs)
            }
        }

        fun closeAllAppSessions(endMs: Long) {
            val activePackages = openActivities.keys.toList()
            for (pkg in activePackages) {
                openActivities.remove(pkg)
                creditPackageSession(pkg, endMs)
            }
            if (packageSessionStart.isNotEmpty()) {
                val remaining = packageSessionStart.keys.toList()
                for (pkg in remaining) {
                    creditPackageSession(pkg, endMs)
                }
            }
        }

        fun closeScreenInteractive(endMs: Long) {
            val rawStartMs = screenInteractiveStart ?: return
            screenInteractiveStart = null
            val clampedStart = maxOf(rawStartMs, windowStartMs)
            val clampedEnd = minOf(endMs, windowEndMs)
            val delta = maxOf(0L, clampedEnd - clampedStart)
            if (delta > 0L) {
                totalScreenOnMs += delta
            }
        }

        for (event in sortedEvents) {
            val ts = event.timestampMs

            // Half-open window [windowStartMs, windowEndMs): events at or after windowEndMs
            // belong to the next window.
            if (ts >= windowEndMs) {
                break
            }

            if (!checkedCarryAcrossStart && ts >= windowStartMs) {
                checkedCarryAcrossStart = true
                if (openActivities.isNotEmpty() || screenInteractiveStart != null) {
                    hadObservedData = true
                }
            }

            if (ts >= windowStartMs) {
                hadObservedData = true
            }

            val pkg = event.packageName
            val cls = event.className.orEmpty()

            when (event.type) {
                UsageEventType.ACTIVITY_RESUMED -> {
                    // Flush/close all OTHER open packages to handle OEMs dropping ACTIVITY_PAUSED.
                    closeAllOtherPackages(pkg, ts)
                    if (pkg.isNotBlank()) {
                        val activities = openActivities.getOrPut(pkg) { mutableSetOf() }
                        if (activities.isEmpty()) {
                            packageSessionStart[pkg] = ts
                            if (ts >= windowStartMs && pkg !in excludedPackages) {
                                launchCountByPackage[pkg] = (launchCountByPackage[pkg] ?: 0) + 1
                            }
                        }
                        activities.add(cls)
                    }
                }

                UsageEventType.ACTIVITY_PAUSED,
                UsageEventType.ACTIVITY_STOPPED -> {
                    val activities = openActivities[pkg]
                    if (activities != null) {
                        activities.remove(cls)
                        if (activities.isEmpty()) {
                            openActivities.remove(pkg)
                            creditPackageSession(pkg, ts)
                        }
                    }
                }

                UsageEventType.SCREEN_NON_INTERACTIVE,
                UsageEventType.KEYGUARD_SHOWN,
                UsageEventType.DEVICE_SHUTDOWN -> {
                    closeAllAppSessions(ts)
                    closeScreenInteractive(ts)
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
                    if (ts >= windowStartMs) {
                        screenOnCount += 1
                    }
                }

                UsageEventType.KEYGUARD_HIDDEN -> {
                    if (ts >= windowStartMs) {
                        unlockCount += 1
                    }
                }

                UsageEventType.OTHER -> Unit
            }
        }

        // If all events occurred before windowStartMs, check whether any open session carried across windowStartMs.
        if (!checkedCarryAcrossStart) {
            if (openActivities.isNotEmpty() || screenInteractiveStart != null) {
                hadObservedData = true
            }
        }

        // Always close any remaining open app sessions and screenInteractiveStart at windowEndMs.
        closeAllAppSessions(windowEndMs)
        closeScreenInteractive(windowEndMs)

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

        return DailyUsageSnapshot(
            date = date,
            timezone = timezone,
            windowStartMs = windowStartMs,
            windowEndMs = windowEndMs,
            isFinal = isFinal,
            totalScreenOnMs = totalScreenOnMs,
            totalAppForegroundMs = totalAppForegroundMs,
            screenOnCount = screenOnCount,
            unlockCount = unlockCount,
            hadObservedData = hadObservedData,
            apps = apps
        )
    }
}
