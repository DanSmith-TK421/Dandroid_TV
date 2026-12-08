package com.dandroid.tv.tado

import java.util.Locale
import kotlin.math.roundToInt

enum class TadoZoneType {
    HEATING,
    HOT_WATER,
    AIR_CONDITIONING,
    UNKNOWN;

    companion object {
        fun fromRaw(raw: String?): TadoZoneType = when (raw?.trim()?.uppercase(Locale.US)) {
            "HEATING" -> HEATING
            "HOT_WATER" -> HOT_WATER
            "AIR_CONDITIONING" -> AIR_CONDITIONING
            else -> UNKNOWN
        }
    }
}

enum class TadoBoilerStatus {
    OFF,
    HOT_WATER_ON,
    HEATING_ON
}

data class TadoDeviceAuthStart(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String,
    val expiresInSec: Int,
    val intervalSec: Int
)

data class TadoTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long
)

data class TadoZoneSummary(
    val id: Int,
    val name: String,
    val type: TadoZoneType
)

data class TadoZoneState(
    val id: Int,
    val name: String,
    val type: TadoZoneType,
    val powerOn: Boolean,
    val insideTempC: Double? = null,
    val targetTempC: Double? = null,
    val humidityPct: Double? = null,
    val heatingPowerPct: Double = 0.0,
    val hasManualOverlay: Boolean = false,
    val overlayTermination: String? = null,
    val online: Boolean = true
) {
    /**
     * Per user rule: heating counts as active whenever any heating zone is calling for heat
     * (heatingPower > 0) OR domestic hot water is switched ON.
     */
    val isCallingForHeat: Boolean
        get() = when (type) {
            TadoZoneType.HOT_WATER -> powerOn
            TadoZoneType.HEATING -> heatingPowerPct > 0.0
            else -> false
        }

    fun formatStatusBadge(hotWaterOn: Boolean): String = when {
        !online -> "OFFLINE"
        !powerOn -> "OFF"
        heatingPowerPct > 0.0 && hotWaterOn -> "HEATING ${heatingPowerPct.roundToInt()}%"
        heatingPowerPct > 0.0 && !hotWaterOn -> "VALVE ${heatingPowerPct.roundToInt()}% · WATER OFF"
        hasManualOverlay -> "MANUAL"
        else -> "SCHEDULE"
    }

    fun formatRoomDetails(): String {
        val parts = ArrayList<String>(4)
        insideTempC?.let { parts += "${formatTemp(it)}°C inside" }
        humidityPct?.let { parts += "${it.roundToInt()}% RH" }
        if (!online) {
            parts += "Offline"
        } else if (powerOn && targetTempC != null) {
            parts += "Target ${formatTemp(targetTempC)}°C"
        } else {
            parts += "Off"
        }
        if (heatingPowerPct > 0.0) {
            parts += "Heating ${heatingPowerPct.roundToInt()}%"
        } else {
            parts += if (hasManualOverlay) "Manual" else "Schedule"
        }
        return parts.joinToString(" · ")
    }

    fun formatHotWaterStatus(): String {
        val parts = ArrayList<String>(3)
        parts += if (powerOn) "ON" else "OFF"
        if (powerOn && targetTempC != null) {
            parts += "${formatTemp(targetTempC)}°C"
        }
        parts += if (hasManualOverlay) {
            if (overlayTermination == "TIMER" && powerOn) "Manual Boost" else "Manual"
        } else {
            "Schedule"
        }
        return parts.joinToString(" · ")
    }

    companion object {
        internal fun formatTemp(tempC: Double): String =
            String.format(Locale.UK, "%.1f", tempC)
    }
}

data class TadoHomeSnapshot(
    val homeId: Long,
    val homeName: String,
    val zones: List<TadoZoneState>,
    val fetchedAtMs: Long
) {
    val isHotWaterOn: Boolean
        get() = hotWaterZone()?.powerOn == true

    val anyRoomCallingForHeat: Boolean
        get() = heatingZones().any { it.heatingPowerPct > 0.0 }

    val isHeatingOn: Boolean
        get() = if (hotWaterZone() != null) {
            isHotWaterOn && anyRoomCallingForHeat
        } else {
            anyRoomCallingForHeat
        }

    val boilerStatus: TadoBoilerStatus
        get() = when {
            isHeatingOn -> TadoBoilerStatus.HEATING_ON
            isHotWaterOn -> TadoBoilerStatus.HOT_WATER_ON
            else -> TadoBoilerStatus.OFF
        }

    fun roomById(zoneId: Int): TadoZoneState? =
        zones.firstOrNull { it.id == zoneId }

    fun heatingZones(): List<TadoZoneState> =
        zones.filter { it.type == TadoZoneType.HEATING }

    fun hotWaterZone(): TadoZoneState? =
        zones.firstOrNull { it.type == TadoZoneType.HOT_WATER }
}
