package com.dandroid.tv.camera

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

enum class DiscoveredKind {
    RTSP_CAMERA,
    TAPO_HUB_OR_CAMERA,
    TAPO_SMART_DEVICE
}

data class DiscoveredLanDevice(
    val ip: String,
    val kind: DiscoveredKind,
    val label: String,
    val rtspOpen: Boolean = false,
    val hubPortsOpen: Boolean = false,
    val encryptType: String = ""
)

/**
 * Read-only local subnet discovery for Tapo RTSP cameras (TCP 554), Tapo H200 hubs / cameras
 * (TCP 443 + 8800), and Tapo plugs/bulbs/switches (UDP 20002 discovery broadcast).
 */
object TapoLanScanner {

    private const val TAPO_DISCOVERY_PORT = 20002
    private const val RTSP_PORT = 554
    private const val TAPO_HTTPS_PORT = 443
    private const val TAPO_STREAM_PORT = 8800
    private const val SCAN_THREADS = 24

    fun testTcpPort(host: String, port: Int, timeoutMs: Int = 2000): Boolean {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || port !in 1..65535) return false
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(cleanHost, port), timeoutMs)
                true
            }
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun scanSubnet(localIpv4: String, timeoutMs: Int = 400): List<DiscoveredLanDevice> {
        val parts = localIpv4.trim().split('.')
        if (parts.size != 4) return emptyList()
        val octets = parts.mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
        if (octets.size != 4) return emptyList()

        val prefix = "${octets[0]}.${octets[1]}.${octets[2]}"
        val devices = ConcurrentHashMap<String, DiscoveredLanDevice>()

        // Step 1: UDP 20002 Tapo smart device discovery (fast ~1.2s broadcast).
        val udpDiscovered = discoverTapoUdp(localIpv4.trim(), "$prefix.255")
        for (dev in udpDiscovered) {
            devices[dev.ip] = dev
        }

        // Step 2: Bounded TCP sweep for RTSP cameras (554) and Tapo hubs/cameras (443 + 8800).
        val pool = Executors.newFixedThreadPool(SCAN_THREADS) { r ->
            Thread(r, "dandroid-lan-scan").apply { isDaemon = true }
        }
        try {
            for (hostOctet in 1..254) {
                val ip = "$prefix.$hostOctet"
                if (ip == localIpv4.trim()) continue
                pool.execute {
                    val rtspOpen = testTcpPort(ip, RTSP_PORT, timeoutMs)
                    val stream8800Open = testTcpPort(ip, TAPO_STREAM_PORT, timeoutMs)
                    val httpsOpen = if (stream8800Open) {
                        testTcpPort(ip, TAPO_HTTPS_PORT, maxOf(timeoutMs, 800))
                    } else {
                        false
                    }
                    if (!rtspOpen && !stream8800Open) return@execute

                    val hubPortsOpen = stream8800Open
                    val existing = devices[ip]
                    val kind = when {
                        rtspOpen -> DiscoveredKind.RTSP_CAMERA
                        hubPortsOpen -> DiscoveredKind.TAPO_HUB_OR_CAMERA
                        else -> existing?.kind ?: DiscoveredKind.TAPO_HUB_OR_CAMERA
                    }
                    val label = when {
                        existing != null && rtspOpen -> "${existing.label} (RTSP 554)"
                        existing != null -> existing.label
                        rtspOpen && httpsOpen -> "Tapo Camera (RTSP 554)"
                        rtspOpen -> "RTSP Camera (554)"
                        httpsOpen -> "Tapo H200 Hub / Camera (443, 8800)"
                        else -> "Tapo Hub / Camera (8800)"
                    }
                    devices[ip] = DiscoveredLanDevice(
                        ip = ip,
                        kind = kind,
                        label = label,
                        rtspOpen = rtspOpen,
                        hubPortsOpen = hubPortsOpen,
                        encryptType = existing?.encryptType.orEmpty()
                    )
                }
            }
            pool.shutdown()
            pool.awaitTermination(12, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            pool.shutdownNow()
        }

        return devices.values.sortedWith(
            compareBy<DiscoveredLanDevice> { it.kind.ordinal }
                .thenBy { it.ip.substringAfterLast('.').toIntOrNull() ?: 999 }
        )
    }

    internal fun buildUdpDiscoveryPacket(): ByteArray {
        val pkt = ByteArray(16)
        pkt[0] = 0x02
        pkt[1] = 0x00
        pkt[2] = 0x00
        pkt[3] = 0x01
        pkt[11] = 0x01
        pkt[12] = 0x5A
        pkt[13] = 0x6B
        pkt[14] = 0x7C
        pkt[15] = 0x8D.toByte()

        val crc = CRC32().apply { update(pkt) }.value
        pkt[12] = ((crc ushr 24) and 0xFF).toByte()
        pkt[13] = ((crc ushr 16) and 0xFF).toByte()
        pkt[14] = ((crc ushr 8) and 0xFF).toByte()
        pkt[15] = (crc and 0xFF).toByte()
        return pkt
    }

    private fun discoverTapoUdp(localIp: String, subnetBroadcast: String): List<DiscoveredLanDevice> {
        val results = mutableMapOf<String, DiscoveredLanDevice>()
        val packet = buildUdpDiscoveryPacket()
        try {
            DatagramSocket(0, InetAddress.getByName(localIp)).use { socket ->
                socket.broadcast = true
                socket.soTimeout = 350
                val targets = listOf(
                    InetAddress.getByName(subnetBroadcast),
                    InetAddress.getByName("255.255.255.255")
                )
                for (target in targets) {
                    socket.send(DatagramPacket(packet, packet.size, target, TAPO_DISCOVERY_PORT))
                }

                val buf = ByteArray(4096)
                val deadline = System.currentTimeMillis() + 1200L
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val recv = DatagramPacket(buf, buf.size)
                        socket.receive(recv)
                        val ip = recv.address.hostAddress ?: continue
                        if (recv.length <= 16 || results.containsKey(ip)) continue
                        val jsonText = String(recv.data, 16, recv.length - 16, StandardCharsets.UTF_8)
                        parseTapoUdpResponse(ip, jsonText)?.let { results[ip] = it }
                    } catch (_: SocketTimeoutException) {
                        // Continue until deadline.
                    }
                }
            }
        } catch (_: IOException) {
            // Network interface may forbid broadcast; continue with TCP probe.
        }
        return results.values.toList()
    }

    internal fun parseTapoUdpResponse(ip: String, jsonText: String): DiscoveredLanDevice? {
        return try {
            val root = JSONObject(jsonText)
            val result = root.optJSONObject("result") ?: return null
            val model = result.optString("device_model").trim()
            val type = result.optString("device_type").trim()
            val encrypt = result.optJSONObject("mgt_encrypt_schm")?.optString("encrypt_type").orEmpty()
            val label = buildString {
                append(if (model.isNotEmpty()) "Tapo $model" else type.ifEmpty { "Tapo Device" })
                if (encrypt.isNotEmpty()) append(" [$encrypt]")
            }
            DiscoveredLanDevice(
                ip = ip,
                kind = DiscoveredKind.TAPO_SMART_DEVICE,
                label = label,
                encryptType = encrypt
            )
        } catch (_: JSONException) {
            null
        }
    }
}
