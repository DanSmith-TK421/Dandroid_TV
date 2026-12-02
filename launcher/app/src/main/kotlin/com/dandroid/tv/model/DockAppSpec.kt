package com.dandroid.tv.model

/** Identifiers for curated core dock specs. */
enum class DockItemId {
    TIVIMATE,
    IPLAYER,
    PRIME,
    YOUTUBE,
    PXPLAY,
    LUNA,
    SURFSHARK,
    SETTINGS
}

/** Static definition and launch candidates for a curated app tile. */
data class DockAppSpec(
    val id: DockItemId,
    val title: String,
    val subtitle: String,
    val candidatePackages: List<String>,
    val iconResName: String,
    val showVpnDot: Boolean,
    val fallbackUrl: String? = null
)

/** Unified resolved tile item shown in the customizable 6-slot dock. */
data class DockTileItem(
    val packageName: String,
    val title: String,
    val spec: DockAppSpec? = null
)

/** Launchable application displayed in the App Drawer or Recents. */
data class InstalledApp(
    val label: String,
    val packageName: String
)