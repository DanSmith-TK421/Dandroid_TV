package com.dandroid.tv.model

/** Identifiers for the 8 items in the pure aerial launcher dock (7 apps + Settings utility). */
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

/** Static definition and launch candidates for a dock tile. */
data class DockAppSpec(
    val id: DockItemId,
    val title: String,
    val subtitle: String,
    val candidatePackages: List<String>,
    val iconResName: String,
    val showVpnDot: Boolean,
    val fallbackUrl: String? = null
)

/** Launchable application displayed in the App Drawer. */
data class InstalledApp(
    val label: String,
    val packageName: String
)