package com.dandroid.tv.data

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.dandroid.tv.model.DockAppSpec
import com.dandroid.tv.model.DockItemId
import com.dandroid.tv.model.DockTileItem
import com.dandroid.tv.model.InstalledApp

/** Resolved launch action for a dock item. */
sealed class LaunchTarget {
    data class PackageIntent(val packageName: String, val intent: Intent) : LaunchTarget()
    data class WebFallback(val url: String) : LaunchTarget()
    data class MissingApp(val primaryPackageId: String) : LaunchTarget()
}

/**
 * Provides the curated app metadata, customizable dock/drawer resolution,
 * Luna web fallback & TCL HDMI Inputs intents, and stub-filtered app discovery.
 */
class AppCatalogRepository(
    private val pm: PackageManager,
    private val lunaFallbackEnabled: Boolean = false,
    private val selfPackageName: String = "com.dandroid.tv"
) {

    /** Returns the core 7 app definitions plus Settings metadata. */
    fun dockApps(): List<DockAppSpec> = CORE_SPECS

    /** Finds matching curated metadata for a package name (e.g. for branded tiles & VPN dots). */
    fun findSpecForPackage(packageName: String): DockAppSpec? =
        CORE_SPECS.firstOrNull { packageName in it.candidatePackages }

    /** Resolves ordered pinned dock keys into displayable [DockTileItem] entries. */
    fun resolveDockItems(pinnedKeys: List<String>): List<DockTileItem> {
        val installedByPkg = listAllLaunchableApps(includeDockHelpers = true).associateBy { it.packageName }
        return pinnedKeys.mapNotNull { key ->
            val trimmed = key.trim()
            if (trimmed.isEmpty()) return@mapNotNull null

            val spec = findSpecForPackage(trimmed)
            if (spec != null) {
                val matchedInstalled = spec.candidatePackages.firstNotNullOfOrNull { installedByPkg[it] }
                DockTileItem(
                    packageName = matchedInstalled?.packageName ?: trimmed,
                    title = matchedInstalled?.label ?: spec.title,
                    spec = spec
                )
            } else {
                val app = installedByPkg[trimmed] ?: return@mapNotNull null
                DockTileItem(
                    packageName = app.packageName,
                    title = app.label,
                    spec = null
                )
            }
        }
    }

    /**
     * Resolves all drawer apps excluding packages currently pinned in the Dock,
     * applying user-saved [customOrder] first and alphabetical ordering for remaining apps.
     */
    fun resolveDrawerApps(
        pinnedDockKeys: Set<String>,
        customOrder: List<String> = emptyList()
    ): List<InstalledApp> {
        val excludedPackages = expandExcludedPackages(pinnedDockKeys)
        val allApps = listAllLaunchableApps().filterNot { it.packageName in excludedPackages }
        if (customOrder.isEmpty()) return allApps

        val rankByPkg = customOrder.withIndex().associate { (index, pkg) -> pkg to index }
        return allApps.sortedWith(
            compareBy<InstalledApp> { rankByPkg[it.packageName] ?: Int.MAX_VALUE }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
                .thenBy { it.packageName }
        )
    }

    /** Resolves a launch target for a curated [DockAppSpec] or arbitrary package name. */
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

    /** Resolves a [DockTileItem] launch target cleanly via its curated spec or direct package lookup. */
    fun resolveTileLaunchTarget(item: DockTileItem): LaunchTarget {
        if (item.spec != null) {
            return resolveLaunchTarget(item.spec)
        }
        val intent = findLaunchIntent(item.packageName)
        return if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            LaunchTarget.PackageIntent(item.packageName, intent)
        } else {
            LaunchTarget.MissingApp(item.packageName)
        }
    }

    /** Finds a launch intent for an arbitrary package (used by App Drawer & Recent Apps). */
    fun findLaunchIntentForPackage(packageName: String): Intent? {
        return findLaunchIntent(packageName)?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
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

    /** Queries Leanback + standard launchable activities, filtering non-user TV stubs and duplicate ITVX. */
    fun listAllLaunchableApps(includeDockHelpers: Boolean = false): List<InstalledApp> {
        val leanbackQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val launcherQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        val resolved = queryIntentActivitiesCompat(leanbackQuery) + queryIntentActivitiesCompat(launcherQuery)
        val uniqueByPackage = linkedMapOf<String, InstalledApp>()

        for (info in resolved) {
            val packageName = info.activityInfo?.packageName?.trim().orEmpty()
            if (packageName.isEmpty() || packageName == selfPackageName) continue
            if (!includeDockHelpers && packageName in HIDDEN_DRAWER_PACKAGES) continue
            if (uniqueByPackage.containsKey(packageName)) continue

            val label = info.loadLabel(pm)
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: packageName
            uniqueByPackage[packageName] = InstalledApp(label = label, packageName = packageName)
        }

        if (!includeDockHelpers && uniqueByPackage.containsKey(STANDALONE_ITVX_PACKAGE)) {
            uniqueByPackage.remove(FREEVIEW_ITV_WRAPPER_PACKAGE)
        }
        if (!includeDockHelpers && uniqueByPackage.containsKey(STANDALONE_CH4_PACKAGE)) {
            uniqueByPackage.remove(FREEVIEW_CH4_WRAPPER_PACKAGE)
        }

        return uniqueByPackage.values.sortedWith(
            compareBy<InstalledApp, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
                .thenBy { it.packageName }
        )
    }

    private fun expandExcludedPackages(pinnedDockKeys: Set<String>): Set<String> {
        val expanded = HashSet<String>(pinnedDockKeys.size * 2)
        for (key in pinnedDockKeys) {
            expanded += key
            val spec = findSpecForPackage(key)
            if (spec != null) {
                expanded += spec.candidatePackages
            }
        }
        return expanded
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
        const val SURFSHARK_PACKAGE = "com.surfshark.vpnclient.android"

        private const val STANDALONE_ITVX_PACKAGE = "air.ITVMobilePlayer"
        private const val FREEVIEW_ITV_WRAPPER_PACKAGE = "uk.co.freeview.itv"
        private const val STANDALONE_CH4_PACKAGE = "com.channel4.ondemand"
        private const val FREEVIEW_CH4_WRAPPER_PACKAGE = "uk.co.freeview.ch4_vod"

        internal val HIDDEN_DRAWER_PACKAGES = setOf(
            "com.android.camera2",
            "com.android.messaging",
            "com.tcl.initsetup",
            "org.chromium.webview_shell",
            "uk.co.freeview.systemdistributor"
        )

        private val CORE_SPECS = listOf(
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
                candidatePackages = listOf(SURFSHARK_PACKAGE),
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