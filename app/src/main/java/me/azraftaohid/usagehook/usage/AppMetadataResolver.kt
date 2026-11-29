package me.azraftaohid.usagehook.usage

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

class AppMetadataResolver(context: Context) {

    private val packageManager: PackageManager = context.applicationContext.packageManager

    /**
     * Scoped cache created once per sync run so PackageManager IPC calls are deduplicated
     * without retaining stale metadata across runs.
     */
    inner class RunCache {
        private val launchablePackages: Set<String> = queryLaunchablePackages()
        private val metadataByPackage = HashMap<String, ResolvedAppMetadata>()

        val defaultHomeLauncherPackage: String? = resolveDefaultHomeLauncherPackage()

        fun resolve(packageName: String): ResolvedAppMetadata {
            return metadataByPackage.getOrPut(packageName) {
                val appName = resolveAppLabel(packageName)
                val isLaunchable = packageName in launchablePackages
                ResolvedAppMetadata(
                    appName = appName,
                    isLaunchable = isLaunchable
                )
            }
        }
    }

    fun newRunCache(): RunCache = RunCache()

    private fun queryLaunchablePackages(): Set<String> {
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(launcherIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }
        return resolveInfos.mapNotNullTo(HashSet()) { it.activityInfo?.packageName }
    }

    private fun resolveDefaultHomeLauncherPackage(): String? {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        val resolveInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.resolveActivity(
                    homeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (_: Exception) {
            null
        }
        val pkg = resolveInfo?.activityInfo?.packageName
        return if (pkg.isNullOrBlank() || pkg == "android") null else pkg
    }

    private fun resolveAppLabel(packageName: String): String {
        return try {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(packageName, 0)
            }
            packageManager.getApplicationLabel(appInfo).toString().ifBlank { packageName }
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        } catch (_: Exception) {
            packageName
        }
    }
}
