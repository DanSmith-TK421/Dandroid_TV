package com.dandroid.tv.upload

import com.dandroid.tv.data.CameraStore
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
    private lateinit var server: CameraSetupServer

    @Before
    fun setUp() {
        store = CameraStore(RuntimeEnvironment.getApplication())
        server = CameraSetupServer(
            cameraStore = store,
            hostAddress = "127.0.0.1",
            preferredPort = 0,
            tokenGenerator = { "testtoken123" },
            portTester = { _, _ -> true },
            subnetScanner = { emptyList() }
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
}
