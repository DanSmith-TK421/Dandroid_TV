package com.dandroid.tv.data

import android.content.Context
import com.dandroid.tv.model.SmartDeviceKind
import com.dandroid.tv.model.SmartDeviceProfile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Local private store for configured Tapo smart plugs and bulbs.
 * Ships empty by default; credentials remain strictly on-device in private SharedPreferences.
 */
class SmartDeviceStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getDevices(): List<SmartDeviceProfile> {
        val raw = prefs.getString(KEY_DEVICES_JSON, null) ?: return emptyList()
        return parseDevicesJson(raw)
    }

    fun getDevice(id: String): SmartDeviceProfile? =
        getDevices().firstOrNull { it.id == id }

    fun saveDevice(profile: SmartDeviceProfile) {
        val current = getDevices().toMutableList()
        val idx = current.indexOfFirst {
            it.id == profile.id || (it.host.trim() == profile.host.trim() && profile.host.isNotBlank())
        }
        if (idx >= 0) {
            current[idx] = profile
        } else {
            current += profile
        }
        persistDevices(current)
    }

    fun deleteDevice(id: String): Boolean {
        val current = getDevices()
        val filtered = current.filterNot { it.id == id }
        if (filtered.size == current.size) return false
        persistDevices(filtered)
        return true
    }

    private fun persistDevices(devices: List<SmartDeviceProfile>) {
        val array = JSONArray()
        for (dev in devices) {
            array.put(
                JSONObject().apply {
                    put("id", dev.id)
                    put("name", dev.name)
                    put("host", dev.host)
                    put("model", dev.model)
                    put("kind", dev.kind.name)
                    put("password", dev.password)
                    put("mac", dev.mac)
                }
            )
        }
        prefs.edit().putString(KEY_DEVICES_JSON, array.toString()).apply()
    }

    private fun parseDevicesJson(raw: String): List<SmartDeviceProfile> {
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<SmartDeviceProfile>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                val host = obj.optString("host").trim()
                if (id.isEmpty() || name.isEmpty() || host.isEmpty()) continue
                val kind = runCatching {
                    SmartDeviceKind.valueOf(obj.optString("kind", SmartDeviceKind.PLUG.name))
                }.getOrDefault(SmartDeviceKind.PLUG)
                result += SmartDeviceProfile(
                    id = id,
                    name = name,
                    host = host,
                    model = obj.optString("model").trim(),
                    kind = kind,
                    password = obj.optString("password"),
                    mac = obj.optString("mac").trim()
                )
            }
            result
        } catch (_: JSONException) {
            emptyList()
        }
    }

    companion object {
        private const val PREFS_NAME = "dandroid_smart_devices"
        private const val KEY_DEVICES_JSON = "smart_devices_json"
    }
}
