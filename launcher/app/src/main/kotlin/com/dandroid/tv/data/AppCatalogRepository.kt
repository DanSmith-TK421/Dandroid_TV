package com.dandroid.tv.data

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.dandroid.tv.model.DockAppSpec
import com.dandroid.tv.model.DockItemId
import com.dandroid.tv.model.InstalledApp

/** Resolved launch action for a dock item. */
sealed class LaunchTarget {
    data class PackageIntent(val packageName: String, val intent: Intent) : LaunchTarget()
    data class WebFallback(val url: String) : LaunchTarget()
    data class MissingApp(val primaryPackageId: String) : LaunchTarget()
}

/**
 * Provides the curated dock catalog, resolves safe launch targets (including candidate fallbacks,
 * Luna web fallback, and TCL HDMI Inputs), and lists all installed launchable TV/phone apps.
 */
class AppCatalogRepository(
    private val pm: PackageManager,
    private val lunaFallbackEnabled: Boolean = false,
    private val selfPackageName: String = "com.dandroid.tv"
) {

    /** Returns the exact 8 dock items (7 core apps + Settings utility). */
    fun dockApps(): List<DockAppSpec> = DOCK_SPECS

    /** Resolves an ordered candidate package intent, Luna web fallback, or missing-app descriptor. */
    fun resolveLaunchTarget(spec: DockAppSpec): LaunchTarget {
        for (packageName in spec.candidatePackages) {
            val intent = findLaunchIntent(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return LaunchTarget.PackageIntent(packageName, intent)
            }
        }

        if (spec.id == DockItemId.LUNA && lunaFallbackEnabled && !spec.fallbackUrl.isNullOrBlank()) {
            return LaunchTarget.WebFallback(spec.fallbackUrl)
        }

        return LaunchTarget.MissingApp(spec.candidatePackages.firstOrNull().orEmpty())
    }

    /**
     * Resolves the TCL HDMI Inputs picker via explicit [preferredComponent] first so it stays
     * independent of stock Google TV Launcher, falling back to `com.android.tv.action.VIEW_INPUTS`.
     */
    fun resolveTvInputsIntent(
        preferredComponent: String = DEFAULT_INPUTS_COMPONENT
    ): Intent? {
        val component = ComponentName.unflattenFromString(preferredComponent)
        if (component != null) {
            val explicitIntent = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (resolveActivityCompat(explicitIntent) != null) {
                return explicitIntent
            }
        }

        val fallbackIntent = Intent(ACTION_VIEW_INPUTS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (resolveActivityCompat(fallbackIntent) != null) fallbackIntent else null
    }

    /** Queries Leanback + standard launchable activities, deduplicated by package and sorted by label. */
    fun listAllLaunchableApps(): List<InstalledApp> {
        val leanbackQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val launcherQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        val resolved = queryIntentActivitiesCompat(leanbackQuery) + queryIntentActivitiesCompat(launcherQuery)
        val uniqueByPackage = linkedMapOf<String, InstalledApp>()

        for (info in resolved) {
            val packageName = info.activityInfo?.packageName?.trim().orEmpty()
            if (packageName.isEmpty() || packageName == selfPackageName) continue
            if (packageName in HIDDEN_DRAWER_PACKAGES) continue
            if (uniqueByPackage.containsKey(packageName)) continue

            val label = info.loadLabel(pm)
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: packageName
            uniqueByPackage[packageName] = InstalledApp(label = label, packageName = packageName)
        }

        if (uniqueByPackage.containsKey(STANDALONE_ITVX_PACKAGE)) {
            uniqueByPackage.remove(FREEVIEW_ITV_WRAPPER_PACKAGE)
        }

        return uniqueByPackage.values.sortedWith(
            compareBy<InstalledApp, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
                .thenBy { it.packageName }
        )
    }

    private fun findLaunchIntent(packageName: String): Intent? {
        return try {
            pm.getLeanbackLaunchIntentForPackage(packageName)
                ?: pm.getLaunchIntentForPackage(packageName)
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun resolveActivityCompat(intent: Intent): ResolveInfo? {
        return try {
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?: pm.resolveActivity(intent, 0)
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun queryIntentActivitiesCompat(intent: Intent): List<ResolveInfo> {
        return try {
            pm.queryIntentActivities(intent, 0)
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    companion object {
        const val DEFAULT_INPUTS_COMPONENT =
            "com.tcl.tv/com.tcl.sourcemenu.sourcemanager.EnableViewInputLauncher"
        const val ACTION_VIEW_INPUTS = "com.android.tv.action.VIEW_INPUTS"

        private const val STANDALONE_ITVX_PACKAGE = "air.ITVMobilePlayer"
        private const val FREEVIEW_ITV_WRAPPER_PACKAGE = "uk.co.freeview.itv"

        internal val HIDDEN_DRAWER_PACKAGES = setOf(
            "com.android.camera2",
            "com.android.messaging",
            "com.tcl.initsetup",
            "org.chromium.webview_shell",
            "uk.co.freeview.systemdistributor"
        )

        private val DOCK_SPECS = listOf(
            DockAppSpec(
                id = DockItemId.TIVIMATE,
                title = "TiviMate",
                subtitle = "Live TV & VOD · VPN Protected",
                candidatePackages = listOf("ar.tvplayer.tv"),
                iconResName = "ic_dock_tivimate",
                showVpnDot = true
            ),
            DockAppSpec(
                id = DockItemId.IPLAYER,
                title = "BBC iPlayer",
                subtitle = "BBC Live & Catch-Up",
                candidatePackages = listOf("uk.co.freeview.bbc", "com.nvidia.bbciplayer"),
                iconResName = "ic_dock_iplayer",
                showVpnDot = false
            ),
            DockAppSpec(
                id = DockItemId.PRIME,
                title = "Prime Video",
                subtitle = "4K HDR Movies & Series",
                candidatePackages = listOf("com.amazon.amazonvideo.livingroom"),
                iconResName = "ic_dock_prime",
                showVpnDot = false
            ),
            DockAppSpec(
                id = DockItemId.YOUTUBE,
                title = "YouTube",
                subtitle = "Videos & Subscriptions",
                candidatePackages = listOf("com.google.android.youtube.tv", "com.teamsmart.videomanager.tv"),
                iconResName = "ic_dock_youtube",
                showVpnDot = false
            ),
            DockAppSpec(
                id = DockItemId.PXPLAY,
                title = "PXPlay",
                subtitle = "PS5 Remote Play",
                candidatePackages = listOf("psplay.grill.com", "com.grill.psplay"),
                iconResName = "ic_dock_pxplay",
                showVpnDot = false
            ),
            DockAppSpec(
                id = DockItemId.LUNA,
                title = "Amazon Luna",
                subtitle = "Cloud Gaming",
                candidatePackages = listOf("com.amazon.spiderpork"),
                iconResName = "ic_dock_luna",
                showVpnDot = false,
                fallbackUrl = "https://luna.amazon.co.uk"
            ),
            DockAppSpec(
                id = DockItemId.SURFSHARK,
                title = "Surfshark",
                subtitle = "VPN · TiviMate Only",
                candidatePackages = listOf("com.surfshark.vpnclient.android"),
                iconResName = "ic_dock_surfshark",
                showVpnDot = true
            ),
            DockAppSpec(
                id = DockItemId.SETTINGS,
                title = "Settings",
                subtitle = "Wallpapers & System Stats",
                candidatePackages = emptyList(),
                iconResName = "ic_dock_settings",
                showVpnDot = false
            )
        )
    }
}