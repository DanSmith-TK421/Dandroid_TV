package com.dandroid.tv.model

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class CameraType {
    RTSP_TAPO,
    RTSP_GENERIC,
    TAPO_HUB_CAMERA,
    TAPO_HUB_DOORBELL
}

enum class PipCorner(val label: String) {
    TOP_RIGHT("Top Right"),
    BOTTOM_RIGHT("Bottom Right"),
    BOTTOM_LEFT("Bottom Left"),
    TOP_LEFT("Top Left");

    fun next(): PipCorner {
        val values = entries
        return values[(ordinal + 1) % values.size]
    }

    companion object {
        fun fromName(name: String?): PipCorner =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: TOP_RIGHT
    }
}

enum class PipSize(val label: String, val widthDp: Float, val heightDp: Float) {
    COMPACT("Compact", 280f, 158f),
    MEDIUM("Medium", 360f, 202f),
    LARGE("Large", 460f, 259f);

    fun next(): PipSize {
        val values = entries
        return values[(ordinal + 1) % values.size]
    }

    companion object {
        fun fromName(name: String?): PipSize =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: MEDIUM
    }
}

enum class WatchSensitivity(val label: String, val thresholdDbfs: Double, val sustainedMs: Long) {
    LOW("Low", -24.0, 1500L),
    MEDIUM("Medium", -31.0, 1200L),
    HIGH("High", -38.0, 900L);

    fun next(): WatchSensitivity {
        val values = entries
        return values[(ordinal + 1) % values.size]
    }

    companion object {
        fun fromName(name: String?): WatchSensitivity =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: MEDIUM
    }
}

data class BabyWatchConfig(
    val enabled: Boolean = false,
    val cameraId: String? = null,
    val motionEnabled: Boolean = true,
    val soundEnabled: Boolean = true,
    val sensitivity: WatchSensitivity = WatchSensitivity.MEDIUM,
    val autoUnmuteOnAlert: Boolean = true,
    val autoHideSeconds: Int = 45
)

data class DoorbellWatchConfig(
    val enabled: Boolean = false,
    val doorbellCameraId: String? = null,
    val autoUnmuteOnRing: Boolean = true,
    val autoHideSeconds: Int = 45
)

data class CameraProfile(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = DEFAULT_RTSP_PORT,
    val username: String = "",
    val password: String = "",
    val hdPath: String = DEFAULT_HD_PATH,
    val pipPath: String = DEFAULT_PIP_PATH,
    val type: CameraType = CameraType.RTSP_TAPO,
    val defaultMuted: Boolean = true,
    val childDeviceId: String = "",
    val model: String = ""
) {

    fun isTapoHubDevice(): Boolean =
        type == CameraType.TAPO_HUB_CAMERA ||
            type == CameraType.TAPO_HUB_DOORBELL ||
            childDeviceId.isNotBlank()

    fun isDoorbell(): Boolean =
        type == CameraType.TAPO_HUB_DOORBELL ||
            model.trim().uppercase().startsWith("D")

    fun buildRtspUri(forPip: Boolean): String {
        val trimmedHost = host.trim()
        if (trimmedHost.startsWith("rtsp://", ignoreCase = true)) {
            return trimmedHost
        }
        val cleanPath = (if (forPip) pipPath else hdPath).trim().trimStart('/')
        val cleanUser = username.trim()
        val auth = if (cleanUser.isNotBlank()) {
            val encodedUser = encodeUriComponent(cleanUser)
            val encodedPass = encodeUriComponent(password)
            "$encodedUser:$encodedPass@"
        } else {
            ""
        }
        val safePort = port.takeIf { it in 1..65535 } ?: DEFAULT_RTSP_PORT
        return if (cleanPath.isEmpty()) {
            "rtsp://$auth$trimmedHost:$safePort"
        } else {
            "rtsp://$auth$trimmedHost:$safePort/$cleanPath"
        }
    }

    /** Returns a display-safe endpoint string without credentials. */
    fun redactedEndpoint(forPip: Boolean = false): String {
        val trimmedHost = host.trim()
        if (isTapoHubDevice()) {
            val safePort = port.takeIf { it in 1..65535 } ?: DEFAULT_HUB_STREAM_PORT
            val modelLabel = model.trim().ifBlank { "Tapo" }
            return "Hub $trimmedHost:$safePort · $modelLabel"
        }
        if (trimmedHost.startsWith("rtsp://", ignoreCase = true)) {
            return trimmedHost.replace(RAW_URI_CREDENTIALS_REGEX, "rtsp://")
        }
        val cleanPath = (if (forPip) pipPath else hdPath).trim().trimStart('/')
        val safePort = port.takeIf { it in 1..65535 } ?: DEFAULT_RTSP_PORT
        return if (cleanPath.isEmpty()) {
            "$trimmedHost:$safePort"
        } else {
            "$trimmedHost:$safePort/$cleanPath"
        }
    }

    fun formatTypeBadge(): String {
        val cleanModel = model.trim()
        if (cleanModel.isNotEmpty()) return cleanModel.uppercase(Locale.US)
        return when (type) {
            CameraType.TAPO_HUB_DOORBELL -> "DOORBELL"
            CameraType.TAPO_HUB_CAMERA -> "HUB CAM"
            CameraType.RTSP_TAPO -> "TAPO"
            CameraType.RTSP_GENERIC -> "RTSP"
        }
    }

    fun formatSourceLabel(): String = when {
        isDoorbell() -> "Tapo Doorbell"
        isTapoHubDevice() -> "Tapo Hub Camera"
        else -> "Local RTSP"
    }

    companion object {
        const val DEFAULT_RTSP_PORT = 554
        const val DEFAULT_HUB_STREAM_PORT = 8800
        const val DEFAULT_HD_PATH = "stream1"
        const val DEFAULT_PIP_PATH = "stream2"
        private val RAW_URI_CREDENTIALS_REGEX = Regex("^rtsp://[^/@]+@", RegexOption.IGNORE_CASE)

        private fun encodeUriComponent(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
