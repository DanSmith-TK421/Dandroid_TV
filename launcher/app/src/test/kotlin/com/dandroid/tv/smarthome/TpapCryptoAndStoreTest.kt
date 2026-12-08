package com.dandroid.tv.smarthome

import android.util.Base64
import com.dandroid.tv.data.SmartDeviceStore
import com.dandroid.tv.model.SmartDeviceKind
import com.dandroid.tv.model.SmartDeviceProfile
import com.dandroid.tv.model.TapoDeviceState
import com.dandroid.tv.ui.SmartHomeOverlayView
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.math.BigInteger
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class TpapCryptoAndStoreTest {

    @Test
    fun tpapCipher_matchesKnownAnswerVectorAndRejectsTampering() {
        val sharedKey = ByteArray(32) { it.toByte() }
        val cipher = TpapCipher(sharedKey, 0x01020304)
        val message = """{"method":"get_device_info"}"""

        val (body, seq) = cipher.encrypt(message)
        assertEquals(0x01020304, seq)
        assertEquals(
            "01020304c0331c1c36a5df4ce0c68e5a27b2667ebf842dc994a3fd24b9e860a60fab76d4b66b9b669d95cca10c012f13",
            with(TpapCrypto) { body.toHexLower() }
        )

        val decrypted = cipher.decrypt(seq, body)
        assertEquals(message, decrypted)

        // Wrong sequence must fail
        var seqRejected = false
        try {
            cipher.decrypt(seq + 1, body)
        } catch (_: IllegalStateException) {
            seqRejected = true
        }
        assertTrue(seqRejected)

        // Tampered ciphertext/tag must fail tag verification
        val tampered = body.clone()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        var tagRejected = false
        try {
            cipher.decrypt(seq, tampered)
        } catch (_: SecurityException) {
            tagRejected = true
        }
        assertTrue(tagRejected)
    }

    @Test
    fun spake2Plus_deriveW0W1MatchesKnownAnswerVector() {
        val (w0, w1) = Spake2Plus.deriveW0W1(
            credential = "f3bbbd66a63d4bf1747940578ec3d0103530e21d",
            salt = "0123456789abcdef".toByteArray(StandardCharsets.US_ASCII),
            iterations = 3000
        )

        assertEquals(
            "f01588c03f935783a7c530a83ab1ade1a3261b13005521b6946dc5c7ad259f2c",
            with(TpapCrypto) { TpapCrypto.bigIntToFixed32(w0).toHexLower() }
        )
        assertEquals(
            "de9bd4a17ba3b23e2a26fbf5ae94010c68f5e0e34388fe6ec227fcb45bd0b42e",
            with(TpapCrypto) { TpapCrypto.bigIntToFixed32(w1).toHexLower() }
        )
    }

    @Test
    fun p256Point_decodesCompressedAndUncompressedAndMatchesGeneratorArithmetic() {
        val mCompressed = TpapCrypto.hexToBytes("02886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f")
        val nCompressed = TpapCrypto.hexToBytes("03d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49")
        val mPt = P256Point.decodeSec1(mCompressed)
        val nPt = P256Point.decodeSec1(nCompressed)
        assertNotNull(mPt)
        assertNotNull(nPt)
        assertEquals(mPt, P256Point.decodeSec1(mPt!!.encodeUncompressed()))
        assertEquals(nPt, P256Point.decodeSec1(nPt!!.encodeUncompressed()))

        val g2 = P256Point.G.twice()
        val gPlusG = P256Point.G + P256Point.G
        assertEquals(g2, gPlusG)
        assertEquals(g2, P256Point.G * BigInteger.valueOf(2))
        assertTrue((P256Point.G * P256Point.N).isInfinity)
    }

    @Test
    fun spake2Plus_fullProverVerifierRoundTrip() {
        val extraCrypt = JSONObject()
            .put("type", "password_shadow")
            .put("params", JSONObject().put("passwd_id", 2))
        val cred = Spake2Plus.deriveCredential("TestTapoPass!", extraCrypt)
        assertEquals(TpapCrypto.sha1HexLower("TestTapoPass!"), cred)

        val salt = ByteArray(16) { (it + 1).toByte() }
        val userRandom = ByteArray(32) { (it + 10).toByte() }
        val devRandom = ByteArray(32) { (it + 50).toByte() }
        val (w0, w1) = Spake2Plus.deriveW0W1(cred, salt, 100)

        val nPt = P256Point.decodeSec1(
            TpapCrypto.hexToBytes("03d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49")
        )!!
        val mPt = P256Point.decodeSec1(
            TpapCrypto.hexToBytes("02886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f")
        )!!
        val yScalar = BigInteger("123456789ABCDEF123456789ABCDEF0123456789ABCDEF", 16)
        val L = P256Point.G * w1
        val Y = P256Point.G * yScalar + nPt * w0
        val yBytes = Y.encodeUncompressed()

        val proof = Spake2Plus.prove(
            credential = cred,
            salt = salt,
            iterations = 100,
            userRandom = userRandom,
            deviceRandom = devRandom,
            deviceShare = yBytes,
            scalarOverride = BigInteger("CAFEBABE00112233445566778899AABBCCDDEEFF", 16)
        )

        // Independent verifier calculation
        val X = P256Point.decodeSec1(proof.share)!!
        val context = TpapCrypto.sha256("PAKE V1".toByteArray(StandardCharsets.US_ASCII), userRandom, devRandom)
        val unmaskedX = X - (mPt * w0)
        val Z = unmaskedX * yScalar
        val V = L * yScalar
        val transcript = Spake2Plus.buildTranscript(
            listOf(
                context,
                ByteArray(0),
                ByteArray(0),
                mPt.encodeUncompressed(),
                nPt.encodeUncompressed(),
                proof.share,
                yBytes,
                Z.encodeUncompressed(),
                V.encodeUncompressed(),
                TpapCrypto.bigIntToFixed32(w0)
            )
        )
        val mainKey = TpapCrypto.sha256(transcript)
        val confirmKeys = TpapCrypto.hkdfSha256(
            mainKey,
            ByteArray(0),
            "ConfirmationKeys".toByteArray(StandardCharsets.US_ASCII),
            64
        )
        val verifierKey = confirmKeys.copyOfRange(32, 64)
        val verifierShared = TpapCrypto.hkdfSha256(
            mainKey,
            ByteArray(0),
            "SharedKey".toByteArray(StandardCharsets.US_ASCII),
            32
        )
        val devConfirm = TpapCrypto.hmacSha256(verifierKey, proof.share)

        assertArrayEquals(verifierShared, proof.sharedKey)
        assertTrue(proof.verifyDeviceConfirm(devConfirm))
        val badConfirm = devConfirm.clone().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(proof.verifyDeviceConfirm(badConfirm))
    }

    @Test
    fun smartDeviceStore_savesUpsertsDeletesAndRedactsCredentials() {
        val store = SmartDeviceStore(RuntimeEnvironment.getApplication())
        assertTrue(store.getDevices().isEmpty())

        val dev1 = SmartDeviceProfile(
            id = "tapo-192.0.2.23",
            name = "Desk Lamp",
            host = "192.0.2.23",
            model = "L510B",
            kind = SmartDeviceKind.BULB,
            password = "SuperSecretPassword!",
            mac = "AA-BB-CC-DD-EE-01"
        )
        store.saveDevice(dev1)
        assertEquals(1, store.getDevices().size)
        assertEquals("192.0.2.23 · L510B", dev1.redactedSummary())
        assertFalse(dev1.redactedSummary().contains("SuperSecret"))

        // Upsert by same host
        store.saveDevice(dev1.copy(id = "tapo-updated", name = "Living Lamp"))
        assertEquals(1, store.getDevices().size)
        assertEquals("Living Lamp", store.getDevices().first().name)

        assertTrue(store.deleteDevice("tapo-updated"))
        assertTrue(store.getDevices().isEmpty())
    }

    @Test
    fun tapoDeviceState_formatsPlugEnergyPlugBulbAndOfflineLines() {
        val energy = TapoDeviceState(
            name = "Desk",
            model = "P110",
            kind = SmartDeviceKind.ENERGY_PLUG,
            isOn = true,
            currentPowerMw = 42_300,
            todayEnergyWh = 410
        )
        assertEquals("ON · 42.3 W · 0.41 kWh today", energy.formatStatusLine())

        val bulb = TapoDeviceState(
            name = "Lamp",
            model = "L510B",
            kind = SmartDeviceKind.BULB,
            isOn = true,
            brightness = 75
        )
        assertEquals("ON · 75%", bulb.formatStatusLine())

        val plugOff = TapoDeviceState(
            name = "Fan",
            model = "P100",
            kind = SmartDeviceKind.PLUG,
            isOn = false
        )
        assertEquals("OFF · P100", plugOff.formatStatusLine())

        assertEquals("Offline · P100", plugOff.copy(online = false).formatStatusLine())

        val b64Nick = Base64.encodeToString("Hall Lamp".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val parsed = TapoTpapClient.parseDeviceInfoResult(
            JSONObject()
                .put("nickname", b64Nick)
                .put("model", "L510B")
                .put("type", "SMART.TAPOBULB")
                .put("device_on", true)
                .put("brightness", 80)
        )
        assertEquals("Hall Lamp", parsed.name)
        assertEquals(SmartDeviceKind.BULB, parsed.kind)
        assertTrue(parsed.isOn)
        assertEquals(80, parsed.brightness)
    }

    @Test
    fun tapoDeviceState_formatsHeroPrimarySecondaryAndKindBadge() {
        val plugOn = TapoDeviceState("Heater", "P100", SmartDeviceKind.PLUG, isOn = true)
        assertEquals("ON", plugOn.formatHeroLabel())
        assertEquals("Power on", plugOn.formatPrimaryMetric())
        assertEquals("P100", plugOn.formatSecondaryMetric())
        assertEquals("P100", plugOn.formatKindBadge())

        val plugOff = TapoDeviceState("Heater", "", SmartDeviceKind.PLUG, isOn = false)
        assertEquals("OFF", plugOff.formatHeroLabel())
        assertEquals("Standby", plugOff.formatPrimaryMetric())
        assertEquals("Smart Plug", plugOff.formatSecondaryMetric())
        assertEquals("PLUG", plugOff.formatKindBadge())
        assertEquals("P100", plugOff.formatKindBadge("p100"))

        val offline = plugOn.copy(online = false)
        assertEquals("OFFLINE", offline.formatHeroLabel())
        assertEquals("Unreachable", offline.formatPrimaryMetric())
        assertEquals("P100", offline.formatSecondaryMetric())

        val energy = TapoDeviceState(
            name = "Tree",
            model = "P110",
            kind = SmartDeviceKind.ENERGY_PLUG,
            isOn = true,
            currentPowerMw = 42_300,
            todayEnergyWh = 410
        )
        assertEquals("ON", energy.formatHeroLabel())
        assertEquals("42.3 W", energy.formatPrimaryMetric())
        assertEquals("0.41 kWh today", energy.formatSecondaryMetric())

        val bulbOn = TapoDeviceState("Utility", "L510", SmartDeviceKind.BULB, isOn = true, brightness = 65)
        assertEquals("65%", bulbOn.formatHeroLabel())
        assertEquals("Light active", bulbOn.formatPrimaryMetric())
        assertEquals("L510", bulbOn.formatSecondaryMetric())
        assertEquals("L510", bulbOn.formatKindBadge())

        val bulbOff = TapoDeviceState("Utility", "", SmartDeviceKind.BULB, isOn = false, brightness = 65)
        assertEquals("OFF", bulbOff.formatHeroLabel())
        assertEquals("Light off", bulbOff.formatPrimaryMetric())
        assertEquals("Dimmer", bulbOff.formatSecondaryMetric())
        assertEquals("LIGHT", bulbOff.formatKindBadge())
    }

    @Test
    fun smartDeviceGridColumns_andSummaryFormattingWorkAcrossCountsAndStates() {
        for (count in 0..4) {
            assertEquals("Expected 2 columns for $count device(s)", 2, SmartHomeOverlayView.smartDeviceGridColumns(count))
        }
        for (count in 5..9) {
            assertEquals("Expected 3 columns for $count device(s)", 3, SmartHomeOverlayView.smartDeviceGridColumns(count))
        }

        assertEquals("", SmartHomeOverlayView.formatSmartDevicesSummary(0, emptyMap()))
        assertEquals("5 devices", SmartHomeOverlayView.formatSmartDevicesSummary(5, emptyMap()))

        val allOff = mapOf(
            "a" to TapoDeviceState("A", "P100", SmartDeviceKind.PLUG, isOn = false),
            "b" to TapoDeviceState("B", "L510", SmartDeviceKind.BULB, isOn = false)
        )
        assertEquals("2 devices · All off", SmartHomeOverlayView.formatSmartDevicesSummary(2, allOff))

        val oneOnNoWatts = mapOf(
            "a" to TapoDeviceState("A", "P100", SmartDeviceKind.PLUG, isOn = true),
            "b" to TapoDeviceState("B", "P100", SmartDeviceKind.PLUG, isOn = false)
        )
        assertEquals("2 devices · 1 ON", SmartHomeOverlayView.formatSmartDevicesSummary(2, oneOnNoWatts))

        val activeWithWatts = mapOf(
            "a" to TapoDeviceState("A", "P110", SmartDeviceKind.ENERGY_PLUG, isOn = true, currentPowerMw = 42_300),
            "b" to TapoDeviceState("B", "P110", SmartDeviceKind.ENERGY_PLUG, isOn = true, currentPowerMw = 10_000),
            "c" to TapoDeviceState("C", "P110", SmartDeviceKind.ENERGY_PLUG, isOn = false, currentPowerMw = 50_000, online = false)
        )
        assertEquals("3 devices · 2 ON · 52.3 W", SmartHomeOverlayView.formatSmartDevicesSummary(3, activeWithWatts))
    }
}
