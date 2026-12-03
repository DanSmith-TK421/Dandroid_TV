package com.dandroid.tv.camera

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pure-Kotlin ITU-T G.711 PCMU (mu-law) and PCMA (A-law) 8-bit -> 16-bit signed PCM decoders
 * plus RMS level calculation in dBFS.
 */
object G711Decoder {

    private val MU_LAW_TABLE = ShortArray(256) { index ->
        val u = index xor 0xFF
        val sign = u and 0x80
        val exponent = (u ushr 4) and 0x07
        val mantissa = u and 0x0F
        val linear = (((mantissa shl 3) + 0x84) shl exponent) - 0x84
        if (sign != 0) (-linear).toShort() else linear.toShort()
    }

    private val A_LAW_TABLE = ShortArray(256) { index ->
        val a = index xor 0x55
        val sign = a and 0x80
        val exponent = (a ushr 4) and 0x07
        val mantissa = a and 0x0F
        val linear = if (exponent == 0) {
            (mantissa shl 4) + 8
        } else {
            ((mantissa shl 4) + 0x108) shl (exponent - 1)
        }
        if (sign == 0) (-linear).toShort() else linear.toShort()
    }

    fun decodeMuLawSample(sample: Byte): Short = MU_LAW_TABLE[sample.toInt() and 0xFF]

    fun decodeALawSample(sample: Byte): Short = A_LAW_TABLE[sample.toInt() and 0xFF]

    fun decodeMuLaw(src: ByteArray, offset: Int, length: Int, dst: ShortArray): Int {
        val count = length.coerceAtMost(src.size - offset).coerceAtMost(dst.size)
        for (i in 0 until count) {
            dst[i] = MU_LAW_TABLE[src[offset + i].toInt() and 0xFF]
        }
        return count
    }

    fun decodeALaw(src: ByteArray, offset: Int, length: Int, dst: ShortArray): Int {
        val count = length.coerceAtMost(src.size - offset).coerceAtMost(dst.size)
        for (i in 0 until count) {
            dst[i] = A_LAW_TABLE[src[offset + i].toInt() and 0xFF]
        }
        return count
    }

    fun computeRmsDbfs(pcm: ShortArray, count: Int): Double {
        if (count <= 0) return -96.0
        val n = count.coerceAtMost(pcm.size)
        var sumSq = 0.0
        for (i in 0 until n) {
            val s = pcm[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / n)
        if (rms <= 1e-6) return -96.0
        return (20.0 * log10(rms / 32768.0)).coerceIn(-96.0, 0.0)
    }
}
