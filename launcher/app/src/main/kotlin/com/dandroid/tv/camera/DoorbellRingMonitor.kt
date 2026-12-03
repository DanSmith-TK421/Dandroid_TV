package com.dandroid.tv.camera

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * Background listener on UDP port 20005 catching instant local LAN broadcast/unicast packets
 * emitted by TP-Link Tapo H200 hubs / D230 doorbells when the doorbell button is pressed.
 */
class DoorbellRingMonitor(
    expectedHubIp: String,
    private val onDoorbellRing: () -> Unit
) {

    private val expectedIp: String = expectedHubIp.trim()

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var socket: DatagramSocket? = null
    private var workerThread: Thread? = null
    private var lastRingTriggerMs: Long = 0L
    private val lock = Any()

    fun start() {
        synchronized(lock) {
            if (running || expectedIp.isEmpty()) return
            running = true
            workerThread = Thread(::runLoop, "dandroid-doorbell-udp").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            runCatching { socket?.close() }
            socket = null
            workerThread?.interrupt()
            workerThread = null
        }
    }

    private fun runLoop() {
        var backoffMs = 2000L
        while (running) {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(DOORBELL_UDP_PORT))
                    broadcast = true
                }
                socket = sock
                backoffMs = 2000L

                val buf = ByteArray(2048)
                while (running) {
                    val packet = DatagramPacket(buf, buf.size)
                    sock.receive(packet)
                    val sourceIp = packet.address?.hostAddress?.trim().orEmpty()
                    val now = System.currentTimeMillis()
                    if (shouldTriggerForPacket(sourceIp, expectedIp, lastRingTriggerMs, now)) {
                        lastRingTriggerMs = now
                        onDoorbellRing()
                    }
                }
            } catch (_: SocketException) {
                if (!running) break
                try {
                    Thread.sleep(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                } catch (_: InterruptedException) {
                    break
                }
            } catch (_: InterruptedException) {
                break
            } finally {
                runCatching { socket?.close() }
                socket = null
            }
        }
    }

    companion object {
        const val DOORBELL_UDP_PORT = 20005
        const val DEFAULT_COOLDOWN_MS = 15_000L

        internal fun shouldTriggerForPacket(
            sourceIp: String,
            expectedHubIp: String,
            lastTriggerMs: Long,
            nowMs: Long,
            cooldownMs: Long = DEFAULT_COOLDOWN_MS
        ): Boolean {
            if (sourceIp.isBlank() || expectedHubIp.isBlank()) return false
            if (!sourceIp.trim().equals(expectedHubIp.trim(), ignoreCase = true)) return false
            if (lastTriggerMs > 0L && nowMs - lastTriggerMs < cooldownMs) return false
            return true
        }
    }
}
