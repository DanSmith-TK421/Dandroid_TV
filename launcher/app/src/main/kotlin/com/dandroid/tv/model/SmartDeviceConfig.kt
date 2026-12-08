package com.dandroid.tv.model

import java.util.Locale

enum class SmartDeviceKind {
    PLUG,
    ENERGY_PLUG,
    BULB
}

/**
 * Saved local Tapo smart plug or bulb configuration (credentials stay strictly in private TV prefs).
 */
data class SmartDeviceProfile(
    val id: String,
    val name: String,
    val host: String,
    val model: String,
    val kind: SmartDeviceKind = SmartDeviceKind.PLUG,
    val password: String = "",
    val mac: String = ""
) {
    /** Returns a display-safe summary without credentials. */
    fun redactedSummary(): String {
        val cleanHost = host.trim()
        val cleanModel = model.trim()
        return if (cleanModel.isNotEmpty()) "$cleanHost · $cleanModel" else cleanHost
    }

    fun isBulb(): Boolean = kind == SmartDeviceKind.BULB
    fun isEnergyPlug(): Boolean = kind == SmartDeviceKind.ENERGY_PLUG
}

/**
 * Live state snapshot queried directly from a Tapo smart device over local TPAP (HTTP port 80).
 */
data class TapoDeviceState(
    val name: String,
    val model: String,
    val kind: SmartDeviceKind,
    val isOn: Boolean,
    val brightness: Int? = null,
    val currentPowerMw: Int? = null,
    val todayEnergyWh: Int? = null,
    val mac: String = "",
    val online: Boolean = true
) {
    fun formatStatusLine(): String {
        if (!online) {
            return if (model.isNotBlank()) "Offline · $model" else "Offline"
        }
        val stateLabel = if (isOn) "ON" else "OFF"
        return when (kind) {
            SmartDeviceKind.BULB -> {
                if (isOn && brightness != null) {
                    "$stateLabel · ${brightness.coerceIn(1, 100)}%"
                } else if (model.isNotBlank()) {
                    "$stateLabel · $model"
                } else {
                    stateLabel
                }
            }
            SmartDeviceKind.ENERGY_PLUG -> {
                val parts = mutableListOf(stateLabel)
                if (currentPowerMw != null && currentPowerMw >= 0) {
                    val watts = currentPowerMw / 1000.0
                    parts += String.format(Locale.US, "%.1f W", watts)
                }
                if (todayEnergyWh != null && todayEnergyWh >= 0) {
                    val kwh = todayEnergyWh / 1000.0
                    parts += String.format(Locale.US, "%.2f kWh today", kwh)
                }
                if (parts.size == 1 && model.isNotBlank()) {
                    parts += model
                }
                parts.joinToString(" · ")
            }
            SmartDeviceKind.PLUG -> {
                if (model.isNotBlank()) "$stateLabel · $model" else stateLabel
            }
        }
    }

    fun formatHeroLabel(): String = when {
        !online -> "OFFLINE"
        kind == SmartDeviceKind.BULB && isOn && brightness != null -> "${brightness.coerceIn(1, 100)}%"
        isOn -> "ON"
        else -> "OFF"
    }

    fun formatPrimaryMetric(): String = when {
        !online -> "Unreachable"
        kind == SmartDeviceKind.ENERGY_PLUG && currentPowerMw != null && currentPowerMw >= 0 ->
            String.format(Locale.US, "%.1f W", currentPowerMw / 1000.0)
        kind == SmartDeviceKind.BULB -> if (isOn) "Light active" else "Light off"
        else -> if (isOn) "Power on" else "Standby"
    }

    fun formatSecondaryMetric(): String = when {
        !online -> model.ifBlank { "Offline" }
        kind == SmartDeviceKind.ENERGY_PLUG && todayEnergyWh != null && todayEnergyWh >= 0 ->
            String.format(Locale.US, "%.2f kWh today", todayEnergyWh / 1000.0)
        kind == SmartDeviceKind.BULB -> model.ifBlank { "Dimmer" }
        else -> model.ifBlank { "Smart Plug" }
    }

    fun formatKindBadge(fallbackModel: String = ""): String {
        val cleanModel = model.ifBlank { fallbackModel }.trim()
        return if (cleanModel.isNotEmpty()) {
            cleanModel.uppercase(Locale.US)
        } else if (kind == SmartDeviceKind.BULB) {
            "LIGHT"
        } else {
            "PLUG"
        }
    }
}
