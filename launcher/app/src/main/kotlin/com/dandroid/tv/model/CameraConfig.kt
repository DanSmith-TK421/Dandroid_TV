package com.dandroid.tv.model

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

enum class CameraType {
    RTSP_TAPO,
    RTSP_GENERIC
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
    val defaultMuted: Boolean = true
) {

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

    companion object {
        const val DEFAULT_RTSP_PORT = 554
        const val DEFAULT_HD_PATH = "stream1"
        const val DEFAULT_PIP_PATH = "stream2"
        private val RAW_URI_CREDENTIALS_REGEX = Regex("^rtsp://[^/@]+@", RegexOption.IGNORE_CASE)

        private fun encodeUriComponent(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
