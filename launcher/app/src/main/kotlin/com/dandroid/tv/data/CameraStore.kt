package com.dandroid.tv.data

import android.content.Context
import com.dandroid.tv.model.BabyWatchConfig
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.model.CameraType
import com.dandroid.tv.model.DoorbellWatchConfig
import com.dandroid.tv.model.PipCorner
import com.dandroid.tv.model.PipSize
import com.dandroid.tv.model.WatchSensitivity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Local private store for configured camera endpoints, PiP corner, and PiP audio preference.
 * Ships empty by default; credentials remain strictly on-device in private SharedPreferences.
 */
class CameraStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getCameras(): List<CameraProfile> {
        val raw = prefs.getString(KEY_CAMERAS_JSON, null) ?: return emptyList()
        return parseCamerasJson(raw)
    }

    fun getCamera(id: String): CameraProfile? =
        getCameras().firstOrNull { it.id == id }

    fun saveCamera(profile: CameraProfile) {
        val current = getCameras().toMutableList()
        val existingIdx = current.indexOfFirst { it.id == profile.id }
        if (existingIdx >= 0) {
            current[existingIdx] = profile
        } else {
            current += profile
        }
        persistCameras(current)
    }

    fun deleteCamera(id: String): Boolean {
        val current = getCameras()
        val filtered = current.filterNot { it.id == id }
        if (filtered.size == current.size) return false
        persistCameras(filtered)
        return true
    }

    fun getPipCorner(): PipCorner =
        PipCorner.fromName(prefs.getString(KEY_PIP_CORNER, PipCorner.TOP_RIGHT.name))

    fun setPipCorner(corner: PipCorner) {
        prefs.edit().putString(KEY_PIP_CORNER, corner.name).apply()
    }

    fun isPipMuted(): Boolean =
        prefs.getBoolean(KEY_PIP_MUTED, true)

    fun setPipMuted(muted: Boolean) {
        prefs.edit().putBoolean(KEY_PIP_MUTED, muted).apply()
    }

    fun getPipSize(): PipSize =
        PipSize.fromName(prefs.getString(KEY_PIP_SIZE, PipSize.MEDIUM.name))

    fun setPipSize(size: PipSize) {
        prefs.edit().putString(KEY_PIP_SIZE, size.name).apply()
    }

    fun getWatchConfig(): BabyWatchConfig {
        return BabyWatchConfig(
            enabled = prefs.getBoolean(KEY_WATCH_ENABLED, false),
            cameraId = prefs.getString(KEY_WATCH_CAMERA_ID, null)?.takeIf { it.isNotBlank() },
            motionEnabled = prefs.getBoolean(KEY_WATCH_MOTION, true),
            soundEnabled = prefs.getBoolean(KEY_WATCH_SOUND, true),
            sensitivity = WatchSensitivity.fromName(
                prefs.getString(KEY_WATCH_SENSITIVITY, WatchSensitivity.MEDIUM.name)
            ),
            autoUnmuteOnAlert = prefs.getBoolean(KEY_WATCH_AUTO_UNMUTE, true),
            autoHideSeconds = prefs.getInt(KEY_WATCH_AUTO_HIDE_SEC, 45).coerceIn(15, 300)
        )
    }

    fun saveWatchConfig(config: BabyWatchConfig) {
        prefs.edit()
            .putBoolean(KEY_WATCH_ENABLED, config.enabled)
            .putString(KEY_WATCH_CAMERA_ID, config.cameraId)
            .putBoolean(KEY_WATCH_MOTION, config.motionEnabled)
            .putBoolean(KEY_WATCH_SOUND, config.soundEnabled)
            .putString(KEY_WATCH_SENSITIVITY, config.sensitivity.name)
            .putBoolean(KEY_WATCH_AUTO_UNMUTE, config.autoUnmuteOnAlert)
            .putInt(KEY_WATCH_AUTO_HIDE_SEC, config.autoHideSeconds.coerceIn(15, 300))
            .apply()
    }

    fun getDoorbellWatchConfig(): DoorbellWatchConfig {
        return DoorbellWatchConfig(
            enabled = prefs.getBoolean(KEY_DOORBELL_ENABLED, false),
            doorbellCameraId = prefs.getString(KEY_DOORBELL_CAMERA_ID, null)?.takeIf { it.isNotBlank() },
            autoUnmuteOnRing = prefs.getBoolean(KEY_DOORBELL_AUTO_UNMUTE, true),
            autoHideSeconds = prefs.getInt(KEY_DOORBELL_AUTO_HIDE_SEC, 45).coerceIn(15, 300)
        )
    }

    fun saveDoorbellWatchConfig(config: DoorbellWatchConfig) {
        prefs.edit()
            .putBoolean(KEY_DOORBELL_ENABLED, config.enabled)
            .putString(KEY_DOORBELL_CAMERA_ID, config.doorbellCameraId)
            .putBoolean(KEY_DOORBELL_AUTO_UNMUTE, config.autoUnmuteOnRing)
            .putInt(KEY_DOORBELL_AUTO_HIDE_SEC, config.autoHideSeconds.coerceIn(15, 300))
            .apply()
    }

    private fun persistCameras(cameras: List<CameraProfile>) {
        val arr = JSONArray()
        for (cam in cameras) {
            arr.put(
                JSONObject().apply {
                    put("id", cam.id)
                    put("name", cam.name)
                    put("host", cam.host)
                    put("port", cam.port)
                    put("username", cam.username)
                    put("password", cam.password)
                    put("hdPath", cam.hdPath)
                    put("pipPath", cam.pipPath)
                    put("type", cam.type.name)
                    put("defaultMuted", cam.defaultMuted)
                    put("childDeviceId", cam.childDeviceId)
                    put("model", cam.model)
                }
            )
        }
        prefs.edit().putString(KEY_CAMERAS_JSON, arr.toString()).apply()
    }

    private fun parseCamerasJson(raw: String): List<CameraProfile> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    val host = obj.optString("host").trim()
                    if (id.isEmpty() || name.isEmpty() || host.isEmpty()) continue
                    val port = obj.optInt("port", CameraProfile.DEFAULT_RTSP_PORT)
                        .takeIf { it in 1..65535 } ?: CameraProfile.DEFAULT_RTSP_PORT
                    val typeName = obj.optString("type", CameraType.RTSP_TAPO.name)
                    val type = CameraType.entries.firstOrNull {
                        it.name.equals(typeName, ignoreCase = true)
                    } ?: CameraType.RTSP_TAPO
                    add(
                        CameraProfile(
                            id = id,
                            name = name,
                            host = host,
                            port = port,
                            username = obj.optString("username", ""),
                            password = obj.optString("password", ""),
                            hdPath = obj.optString("hdPath", CameraProfile.DEFAULT_HD_PATH)
                                .ifBlank { CameraProfile.DEFAULT_HD_PATH },
                            pipPath = obj.optString("pipPath", CameraProfile.DEFAULT_PIP_PATH)
                                .ifBlank { CameraProfile.DEFAULT_PIP_PATH },
                            type = type,
                            defaultMuted = obj.optBoolean("defaultMuted", true),
                            childDeviceId = obj.optString("childDeviceId", ""),
                            model = obj.optString("model", "")
                        )
                    )
                }
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    companion object {
        internal const val PREFS_NAME = "dandroid_cameras"
        private const val KEY_CAMERAS_JSON = "cameras_json"
        private const val KEY_PIP_CORNER = "pip_corner"
        private const val KEY_PIP_MUTED = "pip_muted"
        private const val KEY_PIP_SIZE = "pip_size"
        private const val KEY_WATCH_ENABLED = "watch_enabled"
        private const val KEY_WATCH_CAMERA_ID = "watch_camera_id"
        private const val KEY_WATCH_MOTION = "watch_motion"
        private const val KEY_WATCH_SOUND = "watch_sound"
        private const val KEY_WATCH_SENSITIVITY = "watch_sensitivity"
        private const val KEY_WATCH_AUTO_UNMUTE = "watch_auto_unmute"
        private const val KEY_WATCH_AUTO_HIDE_SEC = "watch_auto_hide_sec"
        private const val KEY_DOORBELL_ENABLED = "doorbell_enabled"
        private const val KEY_DOORBELL_CAMERA_ID = "doorbell_camera_id"
        private const val KEY_DOORBELL_AUTO_UNMUTE = "doorbell_auto_unmute"
        private const val KEY_DOORBELL_AUTO_HIDE_SEC = "doorbell_auto_hide_sec"
    }
}
