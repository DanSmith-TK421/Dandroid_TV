package com.dandroid.tv.upload

import com.dandroid.tv.camera.TapoHubChildDevice
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.SmartDeviceStore
import com.dandroid.tv.model.CameraType
import com.dandroid.tv.model.SmartDeviceKind
import com.dandroid.tv.model.TapoDeviceState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class CameraSetupServerTest {

    private lateinit var store: CameraStore
    private lateinit var smartStore: SmartDeviceStore
    private lateinit var server: CameraSetupServer

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        store = CameraStore(app)
        smartStore = SmartDeviceStore(app)
        server = CameraSetupServer(
            cameraStore = store,
            hostAddress = "127.0.0.1",
            preferredPort = 0,
            tokenGenerator = { "testtoken123" },
            portTester = { _, _ -> true },
            subnetScanner = { emptyList() },
            hubDiscoverer = { _, _ ->
                Result.success(
                    listOf(
                        TapoHubChildDevice(
                            deviceId = "DEV_DOOR_1",
                            name = "Front Door",
                            model = "D230",
                            deviceType = "SMART.TAPODOORBELL",
                            isDoorbell = true
                        ),
                        TapoHubChildDevice(
                            deviceId = "DEV_CAM_2",
                            name = "Garden Cam",
                            model = "C400",
                            deviceType = "SMART.IPCAMERA",
                            isDoorbell = false
                        )
                    )
                )
            },
            smartDeviceStore = smartStore,
            smartDeviceDiscoverer = { _, _ ->
                Result.success(
                    TapoDeviceState(
                        name = "Lounge Lamp",
                        model = "L510B",
                        kind = SmartDeviceKind.BULB,
                        isOn = true,
                        brightness = 70,
                        mac = "AA-BB-CC-DD-EE-01"
                    )
                )
            }
        )
    }

    @After
    fun tearDown() {
        server.stopSession()
    }

    @Test
    fun missingOrWrongToken_returns403_andValidTokenServesHtml() {
        val url = server.startSession()
        assertTrue(server.isRunning())
        val port = server.boundPort

        val missingConn = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
        assertEquals(403, missingConn.responseCode)
        missingConn.disconnect()

        val wrongConn = URL("http://127.0.0.1:$port/?token=bad").openConnection() as HttpURLConnection
        assertEquals(403, wrongConn.responseCode)
        wrongConn.disconnect()

        val okConn = URL(url).openConnection() as HttpURLConnection
        assertEquals(200, okConn.responseCode)
        val html = okConn.inputStream.bufferedReader().readText()
        assertTrue(html.contains("Dandroid TV · Camera Setup"))
        okConn.disconnect()
    }

    @Test
    fun postAddAndDeleteCamera_updatesCameraStore_andStopSessionShutsDown() {
        server.startSession()
        val port = server.boundPort

        val addConn = (URL("http://127.0.0.1:$port/api/cameras?token=testtoken123")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        val payload = """{"name":"Baby Cam","host":"192.0.2.30","port":554,"username":"u","password":"p"}"""
        addConn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
        assertEquals(200, addConn.responseCode)
        addConn.disconnect()

        val saved = store.getCameras()
        assertEquals(1, saved.size)
        assertEquals("Baby Cam", saved[0].name)
        val savedId = saved[0].id

        val delConn = (URL("http://127.0.0.1:$port/api/cameras/delete?token=testtoken123")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        delConn.outputStream.use {
            it.write("""{"id":"$savedId"}""".toByteArray(StandardCharsets.UTF_8))
        }
        assertEquals(200, delConn.responseCode)
        delConn.disconnect()

        assertTrue(store.getCameras().isEmpty())

        server.stopSession()
        assertFalse(server.isRunning())
    }

    @Test
    fun postHubImport_importsDoorbellAndExteriorCameras_andPreselectsDoorbellWatch() {
        server.startSession()
        val port = server.boundPort

        val importConn = (URL("http://127.0.0.1:$port/api/hub/import?token=testtoken123")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        importConn.outputStream.use {
            it.write("""{"hubIp":"192.0.2.20","cloudPassword":"secret"}""".toByteArray(StandardCharsets.UTF_8))
        }
        assertEquals(200, importConn.responseCode)
        val respBody = importConn.inputStream.bufferedReader().readText()
        assertTrue(respBody.contains(""""imported":2"""))
        importConn.disconnect()

        val saved = store.getCameras()
        assertEquals(2, saved.size)
        assertEquals(CameraType.TAPO_HUB_DOORBELL, saved[0].type)
        assertEquals(CameraType.TAPO_HUB_CAMERA, saved[1].type)
        assertEquals("hub-192.0.2.20-DEV_DOOR_1", store.getDoorbellWatchConfig().doorbellCameraId)
    }

    @Test
    fun postSmartImportGetAndDelete_updatesSmartDeviceStore() {
        server.startSession()
        val port = server.boundPort

        val importConn = (URL("http://127.0.0.1:$port/api/smart/import?token=testtoken123")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        importConn.outputStream.use {
            it.write("""{"deviceIp":"192.0.2.24","cloudPassword":"secret"}""".toByteArray(StandardCharsets.UTF_8))
        }
        assertEquals(200, importConn.responseCode)
        val importBody = importConn.inputStream.bufferedReader().readText()
        assertTrue(importBody.contains("Lounge Lamp"))
        importConn.disconnect()

        val listConn = URL("http://127.0.0.1:$port/api/smart?token=testtoken123").openConnection() as HttpURLConnection
        assertEquals(200, listConn.responseCode)
        val listBody = listConn.inputStream.bufferedReader().readText()
        assertTrue(listBody.contains("192.0.2.24"))
        assertFalse(listBody.contains("secret"))
        listConn.disconnect()

        assertEquals(1, smartStore.getDevices().size)
        val savedId = smartStore.getDevices().first().id

        val delConn = (URL("http://127.0.0.1:$port/api/smart/delete?token=testtoken123")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        delConn.outputStream.use {
            it.write("""{"id":"$savedId"}""".toByteArray(StandardCharsets.UTF_8))
        }
        assertEquals(200, delConn.responseCode)
        delConn.disconnect()

        assertTrue(smartStore.getDevices().isEmpty())
    }
}
