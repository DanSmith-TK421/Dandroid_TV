package com.dandroid.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class NetworkStatusMonitorTest {

    private lateinit var context: Context
    private lateinit var cm: ConnectivityManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    @Test
    fun getLocalIpv4_prefersPhysicalLanOverTun0() {
        val monitor = NetworkStatusMonitor(context) {
            listOf(
                InterfaceSnapshot("tun0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.14.0.2")),
                InterfaceSnapshot("ppp0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.88.0.5")),
                InterfaceSnapshot("wg0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.66.66.2")),
                InterfaceSnapshot("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.86.41"))
            )
        }

        assertEquals("192.168.86.41", monitor.getLocalIpv4())
    }

    @Test
    fun getLocalIpv4_returnsNullWhenOnlyVpnInterfacesArePresent() {
        val monitor = NetworkStatusMonitor(context) {
            listOf(
                InterfaceSnapshot("tun0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.14.0.2")),
                InterfaceSnapshot("wg-surfshark", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.66.0.9")),
                InterfaceSnapshot("lo", isUp = true, isLoopback = true, ipv4Addresses = listOf("127.0.0.1"))
            )
        }

        assertNull(monitor.getLocalIpv4())
    }

    @Test
    fun getLocalIpv4_prefersEthernetOverWifiAndIgnoresLoopbackLinkLocal() {
        val ethPreferredMonitor = NetworkStatusMonitor(context) {
            listOf(
                InterfaceSnapshot("lo", isUp = true, isLoopback = true, ipv4Addresses = listOf("127.0.0.1")),
                InterfaceSnapshot("wlan0", isUp = true, isLoopback = false, ipv4Addresses = listOf("169.254.10.20", "192.168.86.99")),
                InterfaceSnapshot("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("169.254.1.5", "192.168.86.41")),
                InterfaceSnapshot("eth1", isUp = false, isLoopback = false, ipv4Addresses = listOf("192.168.1.2"))
            )
        }
        assertEquals("192.168.86.41", ethPreferredMonitor.getLocalIpv4())

        val wifiFallbackMonitor = NetworkStatusMonitor(context) {
            listOf(
                InterfaceSnapshot("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("169.254.1.5")),
                InterfaceSnapshot("wlan0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.86.99"))
            )
        }
        assertEquals("192.168.86.99", wifiFallbackMonitor.getLocalIpv4())
    }

    @Test
    fun currentState_detectsVpnActiveAndEthernetTransport() {
        val shadowCm = shadowOf(cm)
        shadowCm.clearAllNetworks()

        val ethNetwork = ShadowNetwork.newInstance(101)
        val ethCaps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        shadowCm.addNetwork(ethNetwork, null)
        shadowCm.setNetworkCapabilities(ethNetwork, ethCaps)

        val vpnNetwork = ShadowNetwork.newInstance(102)
        val vpnCaps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        }
        shadowCm.addNetwork(vpnNetwork, null)
        shadowCm.setNetworkCapabilities(vpnNetwork, vpnCaps)

        val monitor = NetworkStatusMonitor(context) {
            listOf(
                InterfaceSnapshot("tun0", isUp = true, isLoopback = false, ipv4Addresses = listOf("10.14.0.2")),
                InterfaceSnapshot("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.86.41"))
            )
        }

        val state = monitor.currentState()

        assertTrue(state.vpnActive)
        assertEquals(NetworkTransport.ETHERNET, state.transport)
        assertEquals("192.168.86.41", state.lanIpv4)
    }

    @Test
    fun currentState_reportsVpnInactiveAndWifiTransport() {
        val shadowCm = shadowOf(cm)
        shadowCm.clearAllNetworks()

        val wifiNetwork = ShadowNetwork.newInstance(201)
        val wifiCaps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        }
        shadowCm.addNetwork(wifiNetwork, null)
        shadowCm.setNetworkCapabilities(wifiNetwork, wifiCaps)

        val monitor = NetworkStatusMonitor(context) {
            listOf(
                InterfaceSnapshot("wlan0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.86.55"))
            )
        }

        val state = monitor.currentState()

        assertFalse(state.vpnActive)
        assertEquals(NetworkTransport.WIFI, state.transport)
        assertEquals("192.168.86.55", state.lanIpv4)
    }

    @Test
    fun registerAndUnregisterListener_handlesLifecycleSafely() {
        val shadowCm = shadowOf(cm)
        shadowCm.clearAllNetworks()
        val ethNetwork = ShadowNetwork.newInstance(301)
        val ethCaps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        shadowCm.addNetwork(ethNetwork, null)
        shadowCm.setNetworkCapabilities(ethNetwork, ethCaps)

        val monitor = NetworkStatusMonitor(context) {
            listOf(InterfaceSnapshot("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.86.41")))
        }
        val received = mutableListOf<NetworkState>()

        monitor.registerListener { received.add(it) }
        assertEquals(1, shadowCm.networkCallbacks.size)
        shadowCm.networkCallbacks.first().onAvailable(ethNetwork)
        assertEquals(listOf(NetworkState(false, NetworkTransport.ETHERNET, "192.168.86.41")), received)

        monitor.unregisterListener()
        assertTrue(shadowCm.networkCallbacks.isEmpty())
        monitor.unregisterListener()
    }
}
