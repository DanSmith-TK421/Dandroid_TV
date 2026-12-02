package com.dandroid.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Collections

/** Physical LAN transport type reported in the launcher top bar. */
enum class NetworkTransport {
    ETHERNET,
    WIFI,
    NONE
}

/** Combined VPN, physical transport, and safe LAN IPv4 snapshot. */
data class NetworkState(
    val vpnActive: Boolean,
    val transport: NetworkTransport,
    val lanIpv4: String?
)

/** Lightweight snapshot of a host network interface for deterministic unit testing. */
data class InterfaceSnapshot(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val ipv4Addresses: List<String>
)

/**
 * Monitors local VPN state, physical LAN transport, and selects a physical RFC1918 LAN IPv4
 * address while excluding virtual VPN interfaces (`tun*`, `ppp*`, `wg*`, etc.).
 */
class NetworkStatusMonitor(
    private val context: Context,
    private val interfaceProvider: () -> List<InterfaceSnapshot> = ::readSystemInterfaces
) {

    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeCallback: ConnectivityManager.NetworkCallback? = null
    private var activeListener: ((NetworkState) -> Unit)? = null

    /** Computes current VPN status, physical LAN transport, and safe LAN IPv4. */
    fun currentState(): NetworkState {
        val cm = connectivityManager
        var vpnActive = false
        var hasEthernet = false
        var hasWifi = false

        if (cm != null) {
            val networks = linkedSetOf<Network>().apply {
                cm.activeNetwork?.let(::add)
                @Suppress("DEPRECATION")
                cm.allNetworks.forEach(::add)
            }
            for (network in networks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    vpnActive = true
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    hasEthernet = true
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    hasWifi = true
                }
            }
        }

        val transport = when {
            hasEthernet -> NetworkTransport.ETHERNET
            hasWifi -> NetworkTransport.WIFI
            else -> NetworkTransport.NONE
        }

        return NetworkState(
            vpnActive = vpnActive,
            transport = transport,
            lanIpv4 = getLocalIpv4()
        )
    }

    /**
     * Selects the preferred physical LAN IPv4 address, preferring Ethernet over Wi-Fi and RFC1918
     * addresses over others while filtering out VPN tunnels, loopback, and link-local addresses.
     */
    fun getLocalIpv4(): String? {
        val candidates = mutableListOf<IpCandidate>()

        for (iface in interfaceProvider()) {
            if (!iface.isUp || iface.isLoopback || isExcludedInterface(iface.name)) continue
            val transportRank = transportPriority(iface.name)

            for (rawIp in iface.ipv4Addresses) {
                val octets = parseIpv4Octets(rawIp) ?: continue
                if (isIgnoredIpv4(octets)) continue
                candidates += IpCandidate(
                    transportRank = transportRank,
                    addressRank = addressPriority(octets),
                    interfaceName = iface.name,
                    ip = rawIp
                )
            }
        }

        return candidates.minWithOrNull(
            compareBy<IpCandidate> { it.transportRank }
                .thenBy { it.addressRank }
                .thenBy { it.interfaceName }
        )?.ip
    }

    /** Registers a callback for network and VPN state transitions on the main thread. */
    fun registerListener(onChanged: (NetworkState) -> Unit) {
        unregisterListener()
        val cm = connectivityManager ?: return

        activeListener = onChanged
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = dispatchState()
            override fun onLost(network: Network) = dispatchState()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                dispatchState()
        }
        activeCallback = callback

        // Removing NET_CAPABILITY_NOT_VPN is required so VPN tunnel connect/disconnect events fire.
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(request, callback)
    }

    /** Unregisters the active network callback safely. */
    fun unregisterListener() {
        val callback = activeCallback
        activeCallback = null
        activeListener = null

        if (callback != null && connectivityManager != null) {
            try {
                connectivityManager.unregisterNetworkCallback(callback)
            } catch (_: IllegalArgumentException) {
                // Already unregistered or never registered cleanly.
            }
        }
    }

    private fun dispatchState() {
        val listener = activeListener ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listener(currentState())
        } else {
            mainHandler.post {
                activeListener?.invoke(currentState())
            }
        }
    }

    private data class IpCandidate(
        val transportRank: Int,
        val addressRank: Int,
        val interfaceName: String,
        val ip: String
    )

    companion object {
        private val EXCLUDED_PREFIXES = listOf(
            "tun",
            "tap",
            "ppp",
            "wg",
            "utun",
            "ipsec",
            "vpn",
            "rmnet",
            "dummy"
        )

        private fun isExcludedInterface(name: String): Boolean {
            val normalized = name.trim().lowercase()
            if (normalized.isEmpty() || normalized == "lo") return true
            return EXCLUDED_PREFIXES.any { normalized.startsWith(it) }
        }

        private fun transportPriority(name: String): Int {
            val normalized = name.trim().lowercase()
            return when {
                normalized.startsWith("eth") || normalized.startsWith("en") -> 0
                normalized.startsWith("wlan") || normalized.startsWith("wl") -> 1
                else -> 2
            }
        }

        private fun parseIpv4Octets(ip: String): IntArray? {
            val parts = ip.trim().split('.')
            if (parts.size != 4) return null
            val octets = IntArray(4)
            for (i in 0..3) {
                val value = parts[i].toIntOrNull() ?: return null
                if (value !in 0..255) return null
                octets[i] = value
            }
            return octets
        }

        private fun isIgnoredIpv4(octets: IntArray): Boolean {
            val first = octets[0]
            val second = octets[1]
            return first == 0 ||
                first == 127 ||
                (first == 169 && second == 254) ||
                first >= 224
        }

        private fun addressPriority(octets: IntArray): Int {
            val first = octets[0]
            val second = octets[1]
            return when {
                first == 192 && second == 168 -> 0
                first == 10 || (first == 172 && second in 16..31) -> 1
                else -> 2
            }
        }

        fun readSystemInterfaces(): List<InterfaceSnapshot> {
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
                Collections.list(interfaces).mapNotNull { nif ->
                    try {
                        val ipv4s = Collections.list(nif.inetAddresses)
                            .filterIsInstance<Inet4Address>()
                            .mapNotNull { it.hostAddress }
                        InterfaceSnapshot(
                            name = nif.name.orEmpty(),
                            isUp = nif.isUp,
                            isLoopback = nif.isLoopback,
                            ipv4Addresses = ipv4s
                        )
                    } catch (_: SocketException) {
                        null
                    }
                }
            } catch (_: SocketException) {
                emptyList()
            }
        }
    }
}
