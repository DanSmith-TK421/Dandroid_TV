package com.dandroid.tv.upload

import com.dandroid.tv.camera.DiscoveredLanDevice
import com.dandroid.tv.camera.TapoHubChildDevice
import com.dandroid.tv.camera.TapoHubClient
import com.dandroid.tv.camera.TapoLanScanner
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.SmartDeviceStore
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.model.CameraType
import com.dandroid.tv.model.SmartDeviceProfile
import com.dandroid.tv.model.TapoDeviceState
import com.dandroid.tv.smarthome.TapoTpapClient
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.BindException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID

/**
 * On-demand LAN HTTP server for configuring RTSP cameras (such as the Tapo C211 baby monitor)
 * from a phone browser via QR code. Bound strictly to [hostAddress] with a per-session random
 * token; shuts down immediately when [stopSession] is called.
 */
class CameraSetupServer(
    private val cameraStore: CameraStore,
    private val hostAddress: String,
    private val preferredPort: Int = 8081,
    private val tokenGenerator: () -> String = ::generateHexToken,
    private val portTester: (String, Int) -> Boolean = { host, port -> TapoLanScanner.testTcpPort(host, port) },
    private val subnetScanner: (String) -> List<DiscoveredLanDevice> = { ip -> TapoLanScanner.scanSubnet(ip) },
    private val hubDiscoverer: (String, String) -> Result<List<TapoHubChildDevice>> = { ip, pass ->
        TapoHubClient.discoverChildDevices(ip, pass)
    },
    private val onCamerasChanged: () -> Unit = {},
    private val smartDeviceStore: SmartDeviceStore? = null,
    private val smartDeviceDiscoverer: (String, String) -> Result<TapoDeviceState> = { ip, pass ->
        TapoTpapClient.discoverDeviceInfo(ip, pass)
    },
    private val onSmartDevicesChanged: () -> Unit = {}
) {

    private val sessionLock = Any()

    @Volatile
    var activeToken: String? = null
        private set

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    private var server: InternalServer? = null

    fun startSession(): String = synchronized(sessionLock) {
        stopSessionLocked()

        val token = tokenGenerator()
        require(token.isNotBlank()) { "Camera setup session token must not be blank" }

        val started = startServerWithFallback(token)
        server = started
        activeToken = token
        boundPort = started.listeningPort
        return "http://$hostAddress:$boundPort/?token=$token"
    }

    fun stopSession() = synchronized(sessionLock) {
        stopSessionLocked()
    }

    fun isRunning(): Boolean {
        val current = server ?: return false
        return activeToken != null && current.isAlive
    }

    private fun stopSessionLocked() {
        val current = server
        server = null
        activeToken = null
        current?.stop()
    }

    private fun startServerWithFallback(sessionToken: String): InternalServer {
        val primary = InternalServer(hostAddress, preferredPort, sessionToken)
        return try {
            primary.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            primary
        } catch (e: BindException) {
            primary.stop()
            if (preferredPort == 0) throw e
            startEphemeralFallback(sessionToken)
        } catch (e: IOException) {
            primary.stop()
            if (preferredPort <= 0) throw e
            startEphemeralFallback(sessionToken)
        }
    }

    private fun startEphemeralFallback(sessionToken: String): InternalServer {
        val fallback = InternalServer(hostAddress, 0, sessionToken)
        try {
            fallback.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            return fallback
        } catch (e: IOException) {
            fallback.stop()
            throw e
        }
    }

    private fun isTokenValid(provided: String?, sessionToken: String): Boolean {
        val current = activeToken ?: return false
        if (provided.isNullOrEmpty()) return false
        val expectedBytes = sessionToken.toByteArray(Charsets.UTF_8)
        val currentBytes = current.toByteArray(Charsets.UTF_8)
        val providedBytes = provided.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(currentBytes, expectedBytes) &&
            MessageDigest.isEqual(currentBytes, providedBytes)
    }

    private inner class InternalServer(
        hostname: String,
        port: Int,
        private val sessionToken: String
    ) : NanoHTTPD(hostname, port) {

        override fun serve(session: IHTTPSession): Response {
            val uri = session.uri.orEmpty()
            val token = session.parameters["token"]?.firstOrNull()
            if (!isTokenValid(token, sessionToken)) {
                return plainResponse(Status.FORBIDDEN, "Forbidden", closeConnection = true)
            }

            return when {
                uri == "/" || uri.isEmpty() -> {
                    if (session.method != Method.GET) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        htmlResponse(Status.OK, buildSetupHtml(sessionToken))
                    }
                }

                uri == "/api/cameras" -> when (session.method) {
                    Method.GET -> jsonResponse(Status.OK, buildCamerasJson())
                    Method.POST -> handleSaveCamera(session)
                    else -> plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                }

                uri == "/api/cameras/delete" -> {
                    if (session.method != Method.POST) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleDeleteCamera(session)
                    }
                }

                uri == "/api/test" -> {
                    if (session.method != Method.GET) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleTestPort(session)
                    }
                }

                uri == "/api/scan" -> {
                    if (session.method != Method.GET) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleScanLan()
                    }
                }

                uri == "/api/hub/import" -> {
                    if (session.method != Method.POST) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleImportHub(session)
                    }
                }

                uri == "/api/smart" -> {
                    if (session.method != Method.GET) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        jsonResponse(Status.OK, buildSmartDevicesJson())
                    }
                }

                uri == "/api/smart/import" -> {
                    if (session.method != Method.POST) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleImportSmartDevice(session)
                    }
                }

                uri == "/api/smart/delete" -> {
                    if (session.method != Method.POST) {
                        plainResponse(Status.METHOD_NOT_ALLOWED, "Method not allowed", closeConnection = true)
                    } else {
                        handleDeleteSmartDevice(session)
                    }
                }

                else -> plainResponse(Status.NOT_FOUND, "Not found", closeConnection = true)
            }
        }

        private fun handleSaveCamera(session: IHTTPSession): Response {
            val fields = parseRequestFields(session)
            val name = fields["name"]?.trim().orEmpty()
            val host = fields["host"]?.trim().orEmpty()
            if (name.isEmpty() || host.isEmpty()) {
                return jsonResponse(Status.BAD_REQUEST, """{"ok":false,"error":"Name and IP/RTSP URL are required"}""")
            }

            val id = fields["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString()
            val port = fields["port"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: CameraProfile.DEFAULT_RTSP_PORT
            val username = fields["username"]?.trim().orEmpty()
            val password = fields["password"].orEmpty()
            val hdPath = fields["hdPath"]?.trim()?.ifBlank { null } ?: CameraProfile.DEFAULT_HD_PATH
            val pipPath = fields["pipPath"]?.trim()?.ifBlank { null } ?: CameraProfile.DEFAULT_PIP_PATH
            val defaultMuted = fields["defaultMuted"]?.trim()?.lowercase(Locale.US)
                ?.let { it == "true" || it == "1" || it == "on" || it == "yes" } ?: true
            val type = if (hdPath == CameraProfile.DEFAULT_HD_PATH && pipPath == CameraProfile.DEFAULT_PIP_PATH) {
                CameraType.RTSP_TAPO
            } else {
                CameraType.RTSP_GENERIC
            }

            val profile = CameraProfile(
                id = id,
                name = name,
                host = host,
                port = port,
                username = username,
                password = password,
                hdPath = hdPath,
                pipPath = pipPath,
                type = type,
                defaultMuted = defaultMuted
            )
            cameraStore.saveCamera(profile)
            onCamerasChanged()

            val resp = JSONObject().apply {
                put("ok", true)
                put("id", id)
            }
            return jsonResponse(Status.OK, resp.toString())
        }

        private fun handleDeleteCamera(session: IHTTPSession): Response {
            val fields = parseRequestFields(session)
            val id = fields["id"]?.trim().orEmpty()
            if (id.isEmpty()) {
                return jsonResponse(Status.BAD_REQUEST, """{"ok":false,"error":"Missing camera id"}""")
            }
            val removed = cameraStore.deleteCamera(id)
            if (removed) {
                onCamerasChanged()
            }
            return jsonResponse(Status.OK, JSONObject().put("ok", removed).toString())
        }

        private fun handleTestPort(session: IHTTPSession): Response {
            val host = session.parameters["host"]?.firstOrNull()?.trim().orEmpty()
            val port = session.parameters["port"]?.firstOrNull()?.trim()?.toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: CameraProfile.DEFAULT_RTSP_PORT
            if (host.isEmpty()) {
                return jsonResponse(Status.BAD_REQUEST, """{"reachable":false,"error":"Missing host"}""")
            }
            val reachable = portTester(host, port)
            val resp = JSONObject().apply {
                put("reachable", reachable)
                put("host", host)
                put("port", port)
            }
            return jsonResponse(Status.OK, resp.toString())
        }

        private fun handleScanLan(): Response {
            val found = subnetScanner(hostAddress)
            val arr = JSONArray()
            for (dev in found) {
                arr.put(
                    JSONObject().apply {
                        put("ip", dev.ip)
                        put("kind", dev.kind.name)
                        put("label", dev.label)
                        put("rtspOpen", dev.rtspOpen)
                        put("hubPortsOpen", dev.hubPortsOpen)
                    }
                )
            }
            return jsonResponse(Status.OK, arr.toString())
        }

        private fun handleImportHub(session: IHTTPSession): Response {
            val fields = parseRequestFields(session)
            val hubIp = fields["hubIp"]?.trim().orEmpty()
            val cloudPassword = fields["cloudPassword"].orEmpty()
            if (hubIp.isEmpty() || cloudPassword.isEmpty()) {
                return jsonResponse(
                    Status.BAD_REQUEST,
                    """{"ok":false,"error":"Hub IP and Tapo cloud password are required"}"""
                )
            }

            val result = hubDiscoverer(hubIp, cloudPassword)
            val children = result.getOrElse { err ->
                val msg = err.message ?: "Unable to connect to Tapo Hub"
                return jsonResponse(
                    Status.BAD_REQUEST,
                    JSONObject().put("ok", false).put("error", msg).toString()
                )
            }

            var firstDoorbellId: String? = null
            val devicesArr = JSONArray()
            for (child in children) {
                val profileId = "hub-$hubIp-${child.deviceId}"
                val profile = CameraProfile(
                    id = profileId,
                    name = child.name,
                    host = hubIp,
                    port = CameraProfile.DEFAULT_HUB_STREAM_PORT,
                    username = "admin",
                    password = cloudPassword,
                    hdPath = "",
                    pipPath = "",
                    type = if (child.isDoorbell) CameraType.TAPO_HUB_DOORBELL else CameraType.TAPO_HUB_CAMERA,
                    defaultMuted = !child.isDoorbell,
                    childDeviceId = child.deviceId,
                    model = child.model
                )
                cameraStore.saveCamera(profile)
                if (child.isDoorbell && firstDoorbellId == null) {
                    firstDoorbellId = profileId
                }
                devicesArr.put(
                    JSONObject()
                        .put("id", profileId)
                        .put("name", child.name)
                        .put("model", child.model)
                        .put("isDoorbell", child.isDoorbell)
                )
            }

            if (firstDoorbellId != null) {
                val dw = cameraStore.getDoorbellWatchConfig()
                if (dw.doorbellCameraId == null) {
                    cameraStore.saveDoorbellWatchConfig(dw.copy(doorbellCameraId = firstDoorbellId))
                }
            }
            onCamerasChanged()

            val resp = JSONObject()
                .put("ok", true)
                .put("imported", children.size)
                .put("devices", devicesArr)
            return jsonResponse(Status.OK, resp.toString())
        }

        private fun handleImportSmartDevice(session: IHTTPSession): Response {
            val store = smartDeviceStore ?: return jsonResponse(
                Status.INTERNAL_ERROR,
                """{"ok":false,"error":"Smart device storage unavailable"}"""
            )
            val fields = parseRequestFields(session)
            val deviceIp = fields["deviceIp"]?.trim().orEmpty()
            val cloudPassword = fields["cloudPassword"].orEmpty()
            if (deviceIp.isEmpty() || cloudPassword.isEmpty()) {
                return jsonResponse(
                    Status.BAD_REQUEST,
                    """{"ok":false,"error":"Device IP and Tapo cloud password are required"}"""
                )
            }

            val result = smartDeviceDiscoverer(deviceIp, cloudPassword)
            val state = result.getOrElse { err ->
                val msg = err.message ?: "Unable to connect to Tapo smart device"
                return jsonResponse(
                    Status.BAD_REQUEST,
                    JSONObject().put("ok", false).put("error", msg).toString()
                )
            }

            val id = "tapo-$deviceIp"
            val profile = SmartDeviceProfile(
                id = id,
                name = state.name,
                host = deviceIp,
                model = state.model,
                kind = state.kind,
                password = cloudPassword,
                mac = state.mac
            )
            store.saveDevice(profile)
            onSmartDevicesChanged()

            val deviceObj = JSONObject()
                .put("id", id)
                .put("name", state.name)
                .put("host", deviceIp)
                .put("model", state.model)
                .put("kind", state.kind.name)
                .put("status", state.formatStatusLine())
            val resp = JSONObject()
                .put("ok", true)
                .put("device", deviceObj)
            return jsonResponse(Status.OK, resp.toString())
        }

        private fun handleDeleteSmartDevice(session: IHTTPSession): Response {
            val store = smartDeviceStore ?: return jsonResponse(
                Status.OK,
                """{"ok":false}"""
            )
            val fields = parseRequestFields(session)
            val id = fields["id"]?.trim().orEmpty()
            if (id.isEmpty()) {
                return jsonResponse(Status.BAD_REQUEST, """{"ok":false,"error":"Missing smart device id"}""")
            }
            val removed = store.deleteDevice(id)
            if (removed) {
                onSmartDevicesChanged()
            }
            return jsonResponse(Status.OK, JSONObject().put("ok", removed).toString())
        }

        private fun buildSmartDevicesJson(): String {
            val arr = JSONArray()
            val devices = smartDeviceStore?.getDevices().orEmpty()
            for (dev in devices) {
                arr.put(
                    JSONObject().apply {
                        put("id", dev.id)
                        put("name", dev.name)
                        put("host", dev.host)
                        put("model", dev.model)
                        put("kind", dev.kind.name)
                        put("summary", dev.redactedSummary())
                    }
                )
            }
            return arr.toString()
        }

        private fun parseRequestFields(session: IHTTPSession): Map<String, String> {
            val files = LinkedHashMap<String, String>()
            return try {
                session.parseBody(files)
                val postData = files["postData"]?.trim()
                if (!postData.isNullOrEmpty() && postData.startsWith("{")) {
                    val obj = JSONObject(postData)
                    buildMap {
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            put(k, obj.optString(k, ""))
                        }
                    }
                } else {
                    buildMap {
                        for ((k, values) in session.parameters) {
                            if (k != "token" && values.isNotEmpty()) {
                                put(k, values.first())
                            }
                        }
                    }
                }
            } catch (_: IOException) {
                emptyMap()
            } catch (_: ResponseException) {
                emptyMap()
            } catch (_: JSONException) {
                emptyMap()
            }
        }

        private fun buildCamerasJson(): String {
            val arr = JSONArray()
            for (cam in cameraStore.getCameras()) {
                arr.put(
                    JSONObject().apply {
                        put("id", cam.id)
                        put("name", cam.name)
                        put("endpoint", cam.redactedEndpoint())
                        put("host", cam.host)
                        put("port", cam.port)
                    }
                )
            }
            return arr.toString()
        }
    }

    private fun htmlResponse(status: Status, html: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "text/html; charset=utf-8", html).apply {
            addHeader("Cache-Control", "no-store")
        }

    private fun jsonResponse(status: Status, json: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", json).apply {
            addHeader("Cache-Control", "no-store")
        }

    private fun plainResponse(status: Status, text: String, closeConnection: Boolean = false): Response =
        NanoHTTPD.newFixedLengthResponse(status, "text/plain; charset=utf-8", text).apply {
            addHeader("Cache-Control", "no-store")
            if (closeConnection) {
                addHeader("Connection", "close")
            }
        }

    private fun buildSetupHtml(token: String): String {
        val safeToken = escapeHtml(token)
        return """<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Dandroid TV · Camera Setup</title>
  <style>
    :root { color-scheme: dark; }
    body {
      margin: 0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: radial-gradient(circle at top right, #1e293b, #050811 65%);
      color: #f1f5f9; min-height: 100vh; padding: 20px; box-sizing: border-box;
    }
    .wrap { max-width: 520px; margin: 0 auto; }
    .card {
      background: rgba(17, 25, 40, 0.88); border: 1px solid rgba(255,255,255,0.14);
      border-radius: 16px; padding: 18px; margin-bottom: 16px;
    }
    h1 { font-size: 20px; margin: 0 0 6px; }
    h2 { font-size: 14px; text-transform: uppercase; letter-spacing: 0.08em; color: #94a3b8; margin: 0 0 12px; }
    p, .tip { font-size: 13px; color: #cbd5e1; line-height: 1.45; margin: 6px 0; }
    label { display: block; font-size: 12px; color: #94a3b8; margin: 10px 0 4px; }
    input[type=text], input[type=password], input[type=number] {
      width: 100%; box-sizing: border-box; padding: 10px 12px; border-radius: 10px;
      border: 1px solid rgba(255,255,255,0.18); background: rgba(5,8,17,0.8);
      color: #f8fafc; font-size: 14px;
    }
    .row { display: flex; gap: 10px; }
    .row > div { flex: 1; }
    button {
      border: 0; border-radius: 10px; padding: 10px 14px; font-weight: 600;
      font-size: 13px; cursor: pointer; background: #38bdf8; color: #04101f;
    }
    button.secondary { background: rgba(255,255,255,0.12); color: #f1f5f9; }
    button.danger { background: rgba(239,68,68,0.22); color: #fca5a5; }
    .list-item {
      display: flex; align-items: center; justify-content: space-between; gap: 10px;
      padding: 10px 12px; border-radius: 10px; background: rgba(255,255,255,0.05); margin-top: 8px;
    }
    .meta { font-size: 12px; color: #94a3b8; }
    .status { margin-top: 10px; font-size: 13px; color: #67e8f9; min-height: 18px; }
    .chk { display: flex; align-items: center; gap: 8px; margin-top: 12px; font-size: 13px; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="card">
      <h1>Dandroid TV · Camera Setup</h1>
      <p>Credentials are stored privately on this TV only. Never synced to any cloud.</p>
      <div class="tip"><strong>Tapo C211 Tip:</strong> In the Tapo mobile app open Camera Settings → Advanced Settings → Camera Account and create a local username &amp; password so RTSP port 554 responds.</div>
    </div>

    <div class="card">
      <h2>Discover LAN Devices</h2>
      <button type="button" class="secondary" onclick="scanLan()">Scan LAN for Cameras &amp; Tapo Hubs</button>
      <div id="scanResults" class="meta" style="margin-top:8px;">Tap Scan LAN to detect RTSP port 554 cameras and Tapo H200 hubs.</div>
    </div>

    <div class="card">
      <h2>Link Tapo H200 Hub (D230 Doorbell &amp; C400)</h2>
      <div class="tip"><strong>Hub Requirement:</strong> Toggle <em>Third-Party Compatibility</em> ON in Tapo App → Me → Third-Party Services, then sign in with your Tapo cloud account password below.</div>
      <form onsubmit="return importHub(event)">
        <div class="row">
          <div>
            <label>H200 Hub IP Address</label>
            <input id="hIp" type="text" placeholder="192.168.1.20" required />
          </div>
          <div>
            <label>Tapo Cloud Password</label>
            <input id="hPass" type="password" autocomplete="off" required />
          </div>
        </div>
        <div class="row" style="margin-top:12px;">
          <button type="submit">Discover &amp; Import Hub Cameras</button>
        </div>
        <div id="hubStatus" class="status"></div>
      </form>
    </div>

    <div class="card">
      <h2>Link Tapo Smart Plug / Bulb (P100 / P110 / L510B)</h2>
      <div class="tip">Uses local TPAP (SPAKE2+) on port 80 with your Tapo cloud password. Passwords are saved privately on this TV only.</div>
      <form onsubmit="return importSmartDevice(event)">
        <div class="row">
          <div>
            <label>Plug / Bulb IP Address</label>
            <input id="sIp" type="text" placeholder="192.168.1.25" required />
          </div>
          <div>
            <label>Tapo Cloud Password</label>
            <input id="sPass" type="password" autocomplete="off" required />
          </div>
        </div>
        <div class="row" style="margin-top:12px;">
          <button type="submit">Link Plug / Bulb to TV</button>
        </div>
        <div id="smartStatus" class="status"></div>
      </form>
    </div>

    <div class="card">
      <h2>Add RTSP Camera (C211)</h2>
      <form id="camForm" onsubmit="return saveCamera(event)">
        <label>Camera Name</label>
        <input id="fName" type="text" placeholder="Baby Monitor (C211)" required />
        <div class="row">
          <div>
            <label>IP Address or rtsp:// URL</label>
            <input id="fHost" type="text" placeholder="192.168.1.50" required />
          </div>
          <div style="max-width:110px;">
            <label>RTSP Port</label>
            <input id="fPort" type="number" value="554" />
          </div>
        </div>
        <div class="row">
          <div>
            <label>Camera Account Username</label>
            <input id="fUser" type="text" autocomplete="off" />
          </div>
          <div>
            <label>Camera Account Password</label>
            <input id="fPass" type="password" autocomplete="off" />
          </div>
        </div>
        <div class="row">
          <div>
            <label>HD Stream Path</label>
            <input id="fHdPath" type="text" value="stream1" />
          </div>
          <div>
            <label>PiP Sub-Stream Path</label>
            <input id="fPipPath" type="text" value="stream2" />
          </div>
        </div>
        <label class="chk"><input id="fMuted" type="checkbox" checked /> Mute audio by default in PiP overlay</label>
        <div class="row" style="margin-top:14px;">
          <button type="submit">Save Camera to TV</button>
          <button type="button" class="secondary" onclick="testEnteredPort()">Test Port</button>
        </div>
        <div id="formStatus" class="status"></div>
      </form>
    </div>

    <div class="card">
      <h2>Configured Cameras on TV</h2>
      <div id="cameraList" class="meta">Loading…</div>
    </div>

    <div class="card">
      <h2>Linked Smart Plugs &amp; Lights</h2>
      <div id="smartList" class="meta">Loading…</div>
    </div>
  </div>

<script>
const TOKEN = "$safeToken";
async function loadCameras() {
  const res = await fetch("/api/cameras?token=" + encodeURIComponent(TOKEN));
  const list = await res.json();
  const box = document.getElementById("cameraList");
  if (!list.length) { box.innerHTML = "No cameras saved on this TV yet."; return; }
  box.innerHTML = "";
  for (const c of list) {
    const row = document.createElement("div");
    row.className = "list-item";
    const left = document.createElement("div");
    left.innerHTML = "<strong>" + esc(c.name) + "</strong><div class='meta'>" + esc(c.endpoint) + "</div>";
    const right = document.createElement("div");
    right.className = "row";
    const btnTest = document.createElement("button");
    btnTest.className = "secondary";
    btnTest.textContent = "Test";
    btnTest.onclick = () => testHostPort(c.host, c.port);
    const btnDel = document.createElement("button");
    btnDel.className = "danger";
    btnDel.textContent = "Remove";
    btnDel.onclick = () => delCamera(c.id);
    right.appendChild(btnTest);
    right.appendChild(btnDel);
    row.appendChild(left);
    row.appendChild(right);
    box.appendChild(row);
  }
}
async function saveCamera(e) {
  e.preventDefault();
  const st = document.getElementById("formStatus");
  st.textContent = "Saving camera…";
  const body = {
    name: document.getElementById("fName").value.trim(),
    host: document.getElementById("fHost").value.trim(),
    port: parseInt(document.getElementById("fPort").value || "554", 10),
    username: document.getElementById("fUser").value.trim(),
    password: document.getElementById("fPass").value,
    hdPath: document.getElementById("fHdPath").value.trim() || "stream1",
    pipPath: document.getElementById("fPipPath").value.trim() || "stream2",
    defaultMuted: document.getElementById("fMuted").checked
  };
  const res = await fetch("/api/cameras?token=" + encodeURIComponent(TOKEN), {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body)
  });
  const data = await res.json();
  st.textContent = data.ok ? "Saved! You can now launch it from Dandroid TV." : ("Save failed: " + (data.error || "error"));
  if (data.ok) {
    document.getElementById("fPass").value = "";
    loadCameras();
  }
  return false;
}
async function delCamera(id) {
  await fetch("/api/cameras/delete?token=" + encodeURIComponent(TOKEN), {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id })
  });
  loadCameras();
}
async function testEnteredPort() {
  return testHostPort(document.getElementById("fHost").value.trim(), document.getElementById("fPort").value || 554);
}
async function testHostPort(host, port) {
  const st = document.getElementById("formStatus");
  if (!host) { st.textContent = "Enter an IP or host first."; return; }
  st.textContent = "Testing " + host + ":" + port + "…";
  const res = await fetch("/api/test?token=" + encodeURIComponent(TOKEN) + "&host=" + encodeURIComponent(host) + "&port=" + encodeURIComponent(port));
  const data = await res.json();
  st.textContent = data.reachable ? ("Reachable: " + host + ":" + port + " is open.") : ("Port " + port + " did not respond on " + host + ".");
}
async function importHub(e) {
  e.preventDefault();
  const st = document.getElementById("hubStatus");
  st.textContent = "Connecting to H200 Hub over LAN (port 443)…";
  const body = {
    hubIp: document.getElementById("hIp").value.trim(),
    cloudPassword: document.getElementById("hPass").value
  };
  const res = await fetch("/api/hub/import?token=" + encodeURIComponent(TOKEN), {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body)
  });
  const data = await res.json();
  if (data.ok) {
    document.getElementById("hPass").value = "";
    const names = (data.devices || []).map(x => x.name + (x.model ? " (" + x.model + ")" : "")).join(", ");
    st.textContent = data.imported > 0
      ? ("Imported " + data.imported + " device(s): " + names)
      : "Hub authenticated, but no cameras/doorbells returned.";
    loadCameras();
  } else {
    st.textContent = "Import failed: " + (data.error || "check Hub IP and cloud password");
  }
  return false;
}
async function scanLan() {
  const box = document.getElementById("scanResults");
  box.textContent = "Scanning subnet…";
  const res = await fetch("/api/scan?token=" + encodeURIComponent(TOKEN));
  const items = await res.json();
  if (!items.length) { box.textContent = "No RTSP or Tapo devices replied yet."; return; }
  box.innerHTML = "";
  for (const d of items) {
    const row = document.createElement("div");
    row.className = "list-item";
    const left = document.createElement("div");
    left.innerHTML = "<strong>" + esc(d.ip) + "</strong><div class='meta'>" + esc(d.label) + "</div>";
    row.appendChild(left);
    if (d.rtspOpen) {
      const btn = document.createElement("button");
      btn.className = "secondary";
      btn.textContent = "Use IP";
      btn.onclick = () => {
        document.getElementById("fHost").value = d.ip;
        if (!document.getElementById("fName").value) document.getElementById("fName").value = "Baby Monitor";
      };
      row.appendChild(btn);
    } else if (d.hubPortsOpen) {
      const btn = document.createElement("button");
      btn.className = "secondary";
      btn.textContent = "Use as Hub";
      btn.onclick = () => {
        document.getElementById("hIp").value = d.ip;
        document.getElementById("hIp").scrollIntoView({ behavior: "smooth", block: "center" });
        document.getElementById("hPass").focus();
      };
      row.appendChild(btn);
    } else {
      const btn = document.createElement("button");
      btn.className = "secondary";
      btn.textContent = "Link Plug/Bulb";
      btn.onclick = () => {
        document.getElementById("sIp").value = d.ip;
        document.getElementById("sIp").scrollIntoView({ behavior: "smooth", block: "center" });
        document.getElementById("sPass").focus();
      };
      row.appendChild(btn);
    }
    box.appendChild(row);
  }
}
async function loadSmartDevices() {
  const res = await fetch("/api/smart?token=" + encodeURIComponent(TOKEN));
  const list = await res.json();
  const box = document.getElementById("smartList");
  if (!list.length) { box.innerHTML = "No smart plugs or bulbs saved on this TV yet."; return; }
  box.innerHTML = "";
  for (const d of list) {
    const row = document.createElement("div");
    row.className = "list-item";
    const left = document.createElement("div");
    left.innerHTML = "<strong>" + esc(d.name) + "</strong><div class='meta'>" + esc(d.summary) + "</div>";
    const right = document.createElement("div");
    right.className = "row";
    const btnDel = document.createElement("button");
    btnDel.className = "danger";
    btnDel.textContent = "Remove";
    btnDel.onclick = () => delSmartDevice(d.id);
    right.appendChild(btnDel);
    row.appendChild(left);
    row.appendChild(right);
    box.appendChild(row);
  }
}
async function importSmartDevice(e) {
  e.preventDefault();
  const st = document.getElementById("smartStatus");
  st.textContent = "Handshaking over local TPAP (port 80)…";
  const body = {
    deviceIp: document.getElementById("sIp").value.trim(),
    cloudPassword: document.getElementById("sPass").value
  };
  const res = await fetch("/api/smart/import?token=" + encodeURIComponent(TOKEN), {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body)
  });
  const data = await res.json();
  if (data.ok && data.device) {
    document.getElementById("sPass").value = "";
    st.textContent = "Linked " + data.device.name + " (" + data.device.status + ")";
    loadSmartDevices();
  } else {
    st.textContent = "Link failed: " + (data.error || "check IP and cloud password");
  }
  return false;
}
async function delSmartDevice(id) {
  await fetch("/api/smart/delete?token=" + encodeURIComponent(TOKEN), {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id })
  });
  loadSmartDevices();
}
function esc(s) {
  return String(s).replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;").replace(/"/g,"&quot;");
}
function applyPrefillFromQuery() {
  const qs = new URLSearchParams(window.location.search);
  const hubIp = qs.get("hubIp");
  const camIp = qs.get("camIp");
  const smartIp = qs.get("smartIp");
  if (hubIp) {
    document.getElementById("hIp").value = hubIp;
    document.getElementById("hIp").scrollIntoView({ block: "center" });
  }
  if (camIp) {
    document.getElementById("fHost").value = camIp;
    if (!document.getElementById("fName").value) document.getElementById("fName").value = "Baby Monitor";
    document.getElementById("fHost").scrollIntoView({ block: "center" });
  }
  if (smartIp) {
    document.getElementById("sIp").value = smartIp;
    document.getElementById("sIp").scrollIntoView({ block: "center" });
  }
}
applyPrefillFromQuery();
loadCameras();
loadSmartDevices();
</script>
</body>
</html>"""
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    companion object {
        private val random = SecureRandom()

        fun generateHexToken(): String {
            val bytes = ByteArray(16)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(Locale.US, it) }
        }
    }
}
