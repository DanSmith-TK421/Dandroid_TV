package com.dandroid.tv.model

import java.io.File

/** Wallpaper display mode for the launcher home canvas. */
enum class WallpaperMode {
    STATIC,
    ROTATION
}

/** Supported automatic wallpaper rotation intervals. */
enum class RotationInterval(val millis: Long, val label: String) {
    ONE_MIN(60_000L, "1M"),
    FIVE_MIN(300_000L, "5M"),
    FIFTEEN_MIN(900_000L, "15M"),
    THIRTY_MIN(1_800_000L, "30M")
}

/** Bundled offline atmospheric wallpaper presets. */
enum class BuiltinPreset(
    val id: String,
    val title: String,
    val drawableResName: String
) {
    DARK_AURORA("dark_aurora", "Dark Aurora", "wp_aurora"),
    WARM_SUNSET("warm_sunset", "Warm Sunset Aerial", "wp_sunset"),
    DEEP_HORIZON("deep_horizon", "Deep Horizon", "wp_horizon")
}

/** Persisted user wallpaper configuration. */
data class WallpaperConfig(
    val mode: WallpaperMode = WallpaperMode.STATIC,
    val interval: RotationInterval = RotationInterval.FIVE_MIN,
    val selectedPreset: BuiltinPreset? = BuiltinPreset.DARK_AURORA,
    val selectedPhotoId: String? = null
)

/** User-uploaded wallpaper photo stored under internal app storage. */
data class UploadedPhoto(
    val id: String,
    val file: File,
    val addedAtEpochMs: Long
)
