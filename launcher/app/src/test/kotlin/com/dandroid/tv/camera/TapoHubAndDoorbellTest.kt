package com.dandroid.tv.camera

import android.util.Base64
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.model.CameraType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class TapoHubAndDoorbellTest {

    @Test
    fun tapoHubClient_encryptType3HandshakeCryptoAndPayloadRoundTrip() {
        val cnonce = "0123456789ABCDEF"
        val serverNonce = "FEDCBA9876543210"
        val cloudPass = "SuperSecretCloudPass!"
        val sha256Pass = TapoHubClient.sha256HexUpper(cloudPass)
        val md5Pass = TapoHubClient.md5HexUpper(cloudPass)

        val expectedConfirmSha256 =
            TapoHubClient.sha256HexUpper("$cnonce$sha256Pass$serverNonce") + serverNonce + cnonce
        assertTrue(TapoHubClient.validateDeviceConfirm(cnonce, serverNonce, sha256Pass, expectedConfirmSha256))
        assertFalse(TapoHubClient.validateDeviceConfirm(cnonce, serverNonce, sha256Pass, "BAD"))

        val expectedConfirmMd5 =
            TapoHubClient.sha256HexUpper("$cnonce$md5Pass$serverNonce") + serverNonce + cnonce
        assertTrue(TapoHubClient.validateDeviceConfirm(cnonce, serverNonce, md5Pass, expectedConfirmMd5))

        val (lsk, ivb) = TapoHubClient.deriveSessionKeys(cnonce, serverNonce, sha256Pass)
        assertEquals(16, lsk.size)
        assertEquals(16, ivb.size)

        val plain = """{"method":"multipleRequest"}""".toByteArray(StandardCharsets.UTF_8)
        val encrypted = TapoHubClient.encryptPayload(plain, lsk, ivb)
        val decrypted = TapoHubClient.decryptPayload(encrypted, lsk, ivb)
        assertArrayEquals(plain, decrypted)

        val tag = TapoHubClient.computeTapoTag(sha256Pass, cnonce, """{"method":"securePassthrough"}""", 42)
        assertEquals(64, tag.length)
        assertEquals(tag.uppercase(), tag)
    }

    @Test
    fun tapoHubClient_parsesChildDevices_decodingBase64AliasAndDoorbellFlag() {
        val b64Alias = Base64.encodeToString("Front Porch".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val json = JSONObject().put(
            "child_device_list",
            JSONArray()
                .put(
                    JSONObject()
                        .put("device_id", "CHILD001")
                        .put("device_model", "D230")
                        .put("device_type", "SMART.TAPODOORBELL")
                        .put("alias", b64Alias)
                        .put("battery_percentage", 88)
                )
                .put(
                    JSONObject()
                        .put("device_id", "CHILD002")
                        .put("device_model", "C400")
                        .put("device_type", "SMART.IPCAMERA")
                        .put("alias", "DrivewayCam")
                        .put("device_name", "C400 1.0")
                        .put("battery_percent", 68)
                )
                .put(
                    JSONObject()
                        .put("device_id", "SENSOR01")
                        .put("device_model", "T100")
                        .put("device_type", "SMART.TAPOSENSOR")
                        .put("device_name", "Hall Sensor")
                )
        )

        val children = TapoHubClient.parseChildDevicesJson(json)
        assertEquals(2, children.size)

        assertEquals("CHILD001", children[0].deviceId)
        assertEquals("Front Porch", children[0].name)
        assertEquals("D230", children[0].model)
        assertTrue(children[0].isDoorbell)
        assertEquals(88, children[0].batteryPercent)

        assertEquals("CHILD002", children[1].deviceId)
        assertEquals("DrivewayCam", children[1].name)
        assertEquals("C400", children[1].model)
        assertEquals(68, children[1].batteryPercent)
        assertFalse(children[1].isDoorbell)
    }

    @Test
    fun tapoStreamDataSource_matchesFourAndTwoDashBoundaries() {
        assertTrue(TapoStreamDataSource.isStreamBoundaryLine("----device-stream-boundary--"))
        assertTrue(TapoStreamDataSource.isStreamBoundaryLine("--device-stream-boundary--"))
        assertFalse(TapoStreamDataSource.isStreamBoundaryLine("Content-Type: video/mp2t"))
        assertTrue(TapoStreamDataSource.isStreamEndBoundaryLine("----device-stream-boundary----"))
        assertTrue(TapoStreamDataSource.isStreamEndBoundaryLine("--device-stream-boundary----"))
        assertFalse(TapoStreamDataSource.isStreamEndBoundaryLine("----device-stream-boundary--"))
    }

    @Test
    fun tapoStreamDataSource_buildsRfc7616Digest_derivesAesKeyAndDecryptsTsChunk() {
        val wwwAuth =
            """Digest realm="TP-Link IP Camera", nonce="abc987", qop="auth", opaque="op123", encrypt_type="3""""
        val passHash = TapoStreamDataSource.selectDigestPasswordHash("MyPass!", wwwAuth)
        assertEquals(TapoHubClient.sha256HexUpper("MyPass!"), passHash)

        val auth = TapoStreamDataSource.buildDigestAuth(
            username = "admin",
            passwordHash = passHash,
            method = "POST",
            requestUri = "/stream?deviceId=CHILD001",
            wwwAuthenticate = wwwAuth,
            cnonceOverride = "deadbeef"
        )
        assertNotNull(auth)
        assertTrue(auth!!.contains("""qop=auth, nc=00000001, cnonce="deadbeef""""))
        assertTrue(auth.contains("""opaque="op123", algorithm=MD5"""))

        val cipherParams = TapoStreamDataSource.deriveStreamCipherParams(
            keyExchangeHeader = """nonce="kex123", encrypt_type="3"""",
            wwwAuthenticateHeader = wwwAuth,
            cloudPassword = "MyPass!"
        )
        assertNotNull(cipherParams)
        assertEquals(16, cipherParams!!.aesKey.size)
        assertEquals(16, cipherParams.aesIv.size)

        val sampleTs = ByteArray(188) { 0x47.toByte() }
        val encCipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        encCipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(cipherParams.aesKey, "AES"),
            IvParameterSpec(cipherParams.aesIv)
        )
        val encrypted = encCipher.doFinal(sampleTs)
        val decrypted = TapoStreamDataSource.decryptTsChunk(encrypted, cipherParams.aesKey, cipherParams.aesIv)
        assertArrayEquals(sampleTs, decrypted)
    }

    @Test
    fun doorbellRingMonitor_matchesExpectedHubIpAndEnforcesCooldown() {
        val hubIp = "192.0.2.20"
        assertFalse(DoorbellRingMonitor.shouldTriggerForPacket("192.0.2.99", hubIp, 0L, 10_000L))
        assertTrue(DoorbellRingMonitor.shouldTriggerForPacket(hubIp, hubIp, 0L, 10_000L))
        assertFalse(DoorbellRingMonitor.shouldTriggerForPacket(hubIp, hubIp, 10_000L, 20_000L))
        assertTrue(DoorbellRingMonitor.shouldTriggerForPacket(hubIp, hubIp, 10_000L, 25_000L))
    }

    @Test
    fun cameraPlayerFactory_createsProgressiveMediaSourceForTapoHub() {
        val hubCamera = CameraProfile(
            id = "hub-doorbell",
            name = "Porch Doorbell",
            host = "192.0.2.20",
            port = 8800,
            username = "admin",
            password = "secret",
            childDeviceId = "CHILD001",
            type = CameraType.TAPO_HUB_DOORBELL
        )
        val source = CameraPlayerFactory.createMediaSource(hubCamera, forPip = true)
        assertTrue(source is ProgressiveMediaSource)
    }
}
