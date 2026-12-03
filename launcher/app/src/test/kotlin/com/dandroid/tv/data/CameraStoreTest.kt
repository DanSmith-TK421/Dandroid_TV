package com.dandroid.tv.data

import android.content.Context
import com.dandroid.tv.model.BabyWatchConfig
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.model.CameraType
import com.dandroid.tv.model.DoorbellWatchConfig
import com.dandroid.tv.model.PipCorner
import com.dandroid.tv.model.PipSize
import com.dandroid.tv.model.WatchSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class CameraStoreTest {

    private lateinit var context: Context
    private lateinit var store: CameraStore

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        store = CameraStore(context)
    }

    @Test
    fun buildRtspUri_encodesSpecialCharacters_andSelectsHdOrPipPath() {
        val profile = CameraProfile(
            id = "cam-1",
            name = "Nursery",
            host = "192.0.2.10",
            port = 554,
            username = "cam user",
            password = "p@ss#1:! ",
            hdPath = "/stream1",
            pipPath = "/stream2"
        )

        assertEquals(
            "rtsp://cam%20user:p%40ss%231%3A%21%20@192.0.2.10:554/stream1",
            profile.buildRtspUri(forPip = false)
        )
        assertEquals(
            "rtsp://cam%20user:p%40ss%231%3A%21%20@192.0.2.10:554/stream2",
            profile.buildRtspUri(forPip = true)
        )
        val redacted = profile.redactedEndpoint()
        assertEquals("192.0.2.10:554/stream1", redacted)
        assertFalse(redacted.contains("p@ss"))
    }

    @Test
    fun buildRtspUri_passesThroughExplicitRtspUrl_andRedactsCredentials() {
        val profile = CameraProfile(
            id = "cam-raw",
            name = "Door Feed",
            host = "rtsp://admin:secretPass@192.0.2.25:8554/live/sub"
        )

        assertEquals(
            "rtsp://admin:secretPass@192.0.2.25:8554/live/sub",
            profile.buildRtspUri(forPip = true)
        )
        val redacted = profile.redactedEndpoint()
        assertEquals("rtsp://192.0.2.25:8554/live/sub", redacted)
        assertFalse(redacted.contains("secretPass"))
    }

    @Test
    fun crudAndPipPreferences_persistInPrivateStore() {
        assertTrue(store.getCameras().isEmpty())

        val first = CameraProfile(id = "nursery", name = "Baby Monitor", host = "192.0.2.15")
        store.saveCamera(first)
        assertEquals(1, store.getCameras().size)
        assertEquals("Baby Monitor", store.getCamera("nursery")?.name)

        store.saveCamera(first.copy(name = "C211 Nursery"))
        assertEquals(1, store.getCameras().size)
        assertEquals("C211 Nursery", store.getCamera("nursery")?.name)

        assertTrue(store.deleteCamera("nursery"))
        assertFalse(store.deleteCamera("nursery"))
        assertNull(store.getCamera("nursery"))

        assertEquals(PipCorner.TOP_RIGHT, store.getPipCorner())
        val nextCorner = PipCorner.TOP_RIGHT.next()
        store.setPipCorner(nextCorner)
        assertEquals(PipCorner.BOTTOM_RIGHT, store.getPipCorner())

        assertTrue(store.isPipMuted())
        store.setPipMuted(false)
        assertFalse(store.isPipMuted())

        assertEquals(PipSize.MEDIUM, store.getPipSize())
        store.setPipSize(PipSize.MEDIUM.next())
        assertEquals(PipSize.LARGE, store.getPipSize())
        store.setPipSize(PipSize.LARGE.next())
        assertEquals(PipSize.COMPACT, store.getPipSize())

        val watchCfg = BabyWatchConfig(
            enabled = true,
            cameraId = "nursery",
            motionEnabled = true,
            soundEnabled = false,
            sensitivity = WatchSensitivity.HIGH,
            autoUnmuteOnAlert = false,
            autoHideSeconds = 60
        )
        store.saveWatchConfig(watchCfg)
        assertEquals(watchCfg, store.getWatchConfig())

        val doorbell = CameraProfile(
            id = "hub-192.0.2.20-D1",
            name = "Front Doorbell",
            host = "192.0.2.20",
            port = 8800,
            username = "admin",
            password = "cloudPassword",
            hdPath = "",
            pipPath = "",
            type = CameraType.TAPO_HUB_DOORBELL,
            defaultMuted = false,
            childDeviceId = "D1",
            model = "D230"
        )
        store.saveCamera(doorbell)
        val reloaded = store.getCamera("hub-192.0.2.20-D1")
        assertTrue(reloaded?.isTapoHubDevice() == true)
        assertTrue(reloaded?.isDoorbell() == true)
        assertEquals("D1", reloaded?.childDeviceId)
        assertEquals("D230", reloaded?.model)
        assertEquals("Hub 192.0.2.20:8800 · D230", reloaded?.redactedEndpoint())
        assertFalse(reloaded?.redactedEndpoint()?.contains("cloudPassword") == true)

        val dbWatch = DoorbellWatchConfig(
            enabled = true,
            doorbellCameraId = doorbell.id,
            autoUnmuteOnRing = true,
            autoHideSeconds = 60
        )
        store.saveDoorbellWatchConfig(dbWatch)
        assertEquals(dbWatch, store.getDoorbellWatchConfig())
    }
}
