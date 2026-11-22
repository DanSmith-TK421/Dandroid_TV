package com.dandroid.tv.model

/** Identifiers for the 9 items in the pure aerial launcher dock (7 apps + 2 utilities). */
enum class DockItemId {
    TIVIMATE,
    IPLAYER,
    PRIME,
    YOUTUBE,
    PXPLAY,
    LUNA,
    SURFSHARK,
    WALLPAPERS,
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

/** Launchable application displayed in the Settings -> All Apps grid. */
data class InstalledApp(
    val label: String,
    val packageName: String
)
