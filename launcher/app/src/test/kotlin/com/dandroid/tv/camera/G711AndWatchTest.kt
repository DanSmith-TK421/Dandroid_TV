package com.dandroid.tv.camera

import com.dandroid.tv.model.WatchSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class G711AndWatchTest {

    @Test
    fun g711Decoder_decodesSilenceAndHighAmplitudeCorrectly() {
        assertEquals(0.toShort(), G711Decoder.decodeMuLawSample(0xFF.toByte()))
        val loudSample = G711Decoder.decodeMuLawSample(0x00.toByte())
        assertTrue("Expected high negative mu-law amplitude, got $loudSample", loudSample < -30000)

        val alawQuiet = G711Decoder.decodeALawSample(0x55.toByte())
        assertTrue("Expected near-zero A-law quiet sample, got $alawQuiet", kotlin.math.abs(alawQuiet.toInt()) <= 16)
        val alawLoud = G711Decoder.decodeALawSample(0x2A.toByte())
        assertTrue("Expected high A-law amplitude, got $alawLoud", kotlin.math.abs(alawLoud.toInt()) > 20000)

        val silence = ShortArray(160) { 0 }
        assertEquals(-96.0, G711Decoder.computeRmsDbfs(silence, silence.size), 0.01)

        val tone = ShortArray(160) { 16384 }
        assertTrue("Half-scale PCM should be near -6 dBFS", G711Decoder.computeRmsDbfs(tone, tone.size) > -7.0)
    }

    @Test
    fun crySoundDetector_ignoresShortPop_triggersOnSustainedCry_andRespectsCooldown() {
        val detector = CrySoundDetector(cooldownMs = 15_000L)
        var t = 1_000L

        // Short 200ms loud pop -> must NOT trigger MEDIUM (1200ms sustained)
        repeat(5) {
            assertFalse(detector.onAudioFrame(-20.0, t, WatchSensitivity.MEDIUM))
            t += 40L
        }
        // Long quiet gap (>1200ms) resets accumulated duration
        t += 1500L
        assertFalse(detector.onAudioFrame(-60.0, t, WatchSensitivity.MEDIUM))

        // Sustained crying (>=1200ms) -> triggers once
        var triggered = false
        for (step in 0 until 20) {
            t += 100L
            if (detector.onAudioFrame(-18.0, t, WatchSensitivity.MEDIUM)) {
                triggered = true
                break
            }
        }
        assertTrue("Sustained crying over threshold should trigger alert", triggered)

        // Within 15s cooldown -> must NOT re-trigger even if loud
        for (step in 0 until 15) {
            t += 100L
            assertFalse(detector.onAudioFrame(-18.0, t, WatchSensitivity.MEDIUM))
        }

        // Different sensitivity levels respect distinct thresholds
        assertFalse(detector.isCurrentlyLoud(-28.0, WatchSensitivity.LOW))
        assertTrue(detector.isCurrentlyLoud(-28.0, WatchSensitivity.MEDIUM))
        assertTrue(detector.isCurrentlyLoud(-35.0, WatchSensitivity.HIGH))
    }

    @Test
    fun onvifMotionMonitor_parsesMotionEvents_andSubscriptionAddress() {
        val subscribeXml = """
            <SOAP-ENV:Envelope>
              <SOAP-ENV:Body>
                <tev:CreatePullPointSubscriptionResponse>
                  <tev:SubscriptionReference>
                    <wsa5:Address>http://192.0.2.10:2020/onvif/pullpoint_0</wsa5:Address>
                  </tev:SubscriptionReference>
                </tev:CreatePullPointSubscriptionResponse>
              </SOAP-ENV:Body>
            </SOAP-ENV:Envelope>
        """.trimIndent()
        assertEquals(
            "http://192.0.2.10:2020/onvif/pullpoint_0",
            OnvifMotionMonitor.extractSubscriptionAddress(subscribeXml)
        )

        val motionTrueXml = """
            <wsnt:NotificationMessage>
              <wsnt:Topic>tns1:RuleEngine/CellMotionDetector/Motion</wsnt:Topic>
              <wsnt:Message><tt:Data><tt:SimpleItem Name="IsMotion" Value="true"/></tt:Data></wsnt:Message>
            </wsnt:NotificationMessage>
        """.trimIndent()
        assertTrue(OnvifMotionMonitor.parseMotionTriggered(motionTrueXml))

        val motionFalseXml = motionTrueXml.replace("true", "false")
        assertFalse(OnvifMotionMonitor.parseMotionTriggered(motionFalseXml))
    }

    @Test
    fun rtspAudioEngine_parsesTapoSdp_rejectsUnsupportedAac_andBuildsDigestHeader() {
        val tapoSdp = """
            v=0
            o=- 1 1 IN IP4 192.0.2.10
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:track1
            m=audio 0 RTP/AVP 0
            a=rtpmap:0 PCMU/8000
            a=control:track2
        """.trimIndent()
        val parsed = RtspG711AudioEngine.parseAudioSdp(tapoSdp, "rtsp://192.0.2.10:554/stream2/")
        assertNotNull(parsed)
        assertEquals(G711Codec.PCMU, parsed!!.codec)
        assertEquals(8000, parsed.sampleRate)
        assertEquals("rtsp://192.0.2.10:554/stream2/track2", parsed.controlUrl)

        val aacSdp = """
            m=audio 0 RTP/AVP 97
            a=rtpmap:97 mpeg4-generic/16000/1
            a=control:track2
        """.trimIndent()
        val parsedAac = RtspG711AudioEngine.parseAudioSdp(aacSdp, "rtsp://192.0.2.10:554/stream1")
        assertNotNull(parsedAac)
        assertNull(parsedAac!!.codec)
        assertEquals("MPEG4-GENERIC", parsedAac.unsupportedCodecName)

        val challenge = RtspG711AudioEngine.parseDigestChallenge(
            """Digest realm="TP-Link IP Camera", nonce="abc123", qop="auth""""
        )
        assertNotNull(challenge)
        assertTrue(challenge!!.qopAuth)
        val header = RtspG711AudioEngine.buildDigestAuthHeader(
            username = "cam",
            password = "secret",
            method = "DESCRIBE",
            uri = "rtsp://192.0.2.10:554/stream2",
            challenge = challenge
        )
        assertTrue(header.contains("""username="cam""""))
        assertTrue(header.contains("qop=auth"))
        assertTrue(header.contains("response=\""))
    }
}
