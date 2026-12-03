package com.dandroid.tv.smarthome

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min

/**
 * Pure-Kotlin cryptographic primitives for TP-Link Tapo TPAP (SPAKE2+ over P-256 per RFC 9383,
 * HKDF-SHA256, PBKDF2-HMAC-SHA256, and RFC 3610 AES-128-CCM).
 */
internal object TpapCrypto {

    private val random = SecureRandom()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    fun sha1HexLower(text: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
            .toHexLower()

    fun md5HexLower(text: String): String =
        MessageDigest.getInstance("MD5")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
            .toHexLower()

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun pbkdf2HmacSha256(password: String, salt: ByteArray, iterations: Int, keyLengthBytes: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, keyLengthBytes * 8)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * 32)) { "Unsupported HKDF length: $length" }
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val out = ByteArrayOutputStream(length)
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val needed = min(t.size, length - out.size())
            out.write(t, 0, needed)
            counter += 1
        }
        return out.toByteArray()
    }

    fun ByteArray.toHexLower(): String = joinToString("") { "%02x".format(Locale.US, it) }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd hex length" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun bigIntToFixed32(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        val out = ByteArray(32)
        if (bytes.size >= 32) {
            System.arraycopy(bytes, bytes.size - 32, out, 0, 32)
        } else {
            System.arraycopy(bytes, 0, out, 32 - bytes.size, bytes.size)
        }
        return out
    }
}

/**
 * Minimal NIST P-256 (`secp256r1`) affine-coordinate elliptic curve point math for SPAKE2+.
 */
internal data class P256Point(val x: BigInteger?, val y: BigInteger?) {

    val isInfinity: Boolean get() = x == null || y == null

    operator fun plus(other: P256Point): P256Point {
        if (isInfinity) return other
        if (other.isInfinity) return this
        val x1 = x!!
        val y1 = y!!
        val x2 = other.x!!
        val y2 = other.y!!
        if (x1 == x2) {
            return if (y1 == y2) twice() else INFINITY
        }
        val lambda = y2.subtract(y1).mod(P).multiply(x2.subtract(x1).mod(P).modInverse(P)).mod(P)
        val x3 = lambda.multiply(lambda).subtract(x1).subtract(x2).mod(P)
        val y3 = lambda.multiply(x1.subtract(x3)).subtract(y1).mod(P)
        return P256Point(x3, y3)
    }

    operator fun minus(other: P256Point): P256Point = this + other.negate()

    fun negate(): P256Point = if (isInfinity) this else P256Point(x, P.subtract(y!!).mod(P))

    fun twice(): P256Point {
        if (isInfinity || y == BigInteger.ZERO) return INFINITY
        val x1 = x!!
        val y1 = y!!
        val num = THREE.multiply(x1).multiply(x1).add(A).mod(P)
        val den = TWO.multiply(y1).mod(P).modInverse(P)
        val lambda = num.multiply(den).mod(P)
        val x3 = lambda.multiply(lambda).subtract(TWO.multiply(x1)).mod(P)
        val y3 = lambda.multiply(x1.subtract(x3)).subtract(y1).mod(P)
        return P256Point(x3, y3)
    }

    operator fun times(scalar: BigInteger): P256Point {
        val k = scalar.mod(N)
        if (k == BigInteger.ZERO || isInfinity) return INFINITY
        var res = INFINITY
        var addend = this
        for (bit in 0 until k.bitLength()) {
            if (k.testBit(bit)) {
                res += addend
            }
            addend = addend.twice()
        }
        return res
    }

    fun encodeUncompressed(): ByteArray {
        require(!isInfinity) { "Cannot encode point at infinity as uncompressed SEC1" }
        val out = ByteArray(65)
        out[0] = 0x04
        val xb = TpapCrypto.bigIntToFixed32(x!!)
        val yb = TpapCrypto.bigIntToFixed32(y!!)
        System.arraycopy(xb, 0, out, 1, 32)
        System.arraycopy(yb, 0, out, 33, 32)
        return out
    }

    companion object {
        private val TWO = BigInteger.valueOf(2)
        private val THREE = BigInteger.valueOf(3)

        val P = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16)
        val A = P.subtract(THREE)
        val B = BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16)
        val N = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
        val G = P256Point(
            BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16),
            BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16)
        )
        val INFINITY = P256Point(null, null)

        private val SQRT_EXP = P.add(BigInteger.ONE).shiftRight(2)

        fun decodeSec1(bytes: ByteArray): P256Point? {
            if (bytes.size == 65 && bytes[0] == 0x04.toByte()) {
                val x = BigInteger(1, bytes.copyOfRange(1, 33))
                val y = BigInteger(1, bytes.copyOfRange(33, 65))
                if (x >= P || y >= P) return null
                return if (isOnCurve(x, y)) P256Point(x, y) else null
            }
            if (bytes.size == 33 && (bytes[0] == 0x02.toByte() || bytes[0] == 0x03.toByte())) {
                val x = BigInteger(1, bytes.copyOfRange(1, 33))
                if (x >= P) return null
                val rhs = curveRhs(x)
                val yCandidate = rhs.modPow(SQRT_EXP, P)
                if (yCandidate.multiply(yCandidate).mod(P) != rhs) return null
                val expectOdd = bytes[0] == 0x03.toByte()
                val y = if (yCandidate.testBit(0) == expectOdd) yCandidate else P.subtract(yCandidate).mod(P)
                return P256Point(x, y)
            }
            return null
        }

        private fun curveRhs(x: BigInteger): BigInteger =
            x.modPow(THREE, P).add(A.multiply(x)).add(B).mod(P)

        private fun isOnCurve(x: BigInteger, y: BigInteger): Boolean =
            y.multiply(y).mod(P) == curveRhs(x)
    }
}

internal data class Spake2Proof(
    val share: ByteArray,
    val confirm: ByteArray,
    val sharedKey: ByteArray,
    val verifierConfirmKey: ByteArray
) {
    fun verifyDeviceConfirm(deviceConfirm: ByteArray): Boolean {
        val expected = TpapCrypto.hmacSha256(verifierConfirmKey, share)
        return MessageDigest.isEqual(expected, deviceConfirm)
    }
}

/**
 * RFC 9383 SPAKE2+ prover tailored for Tapo TPAP P-256 + SHA-256 + HKDF-SHA256 + HMAC-SHA256.
 */
internal object Spake2Plus {

    private val M = P256Point.decodeSec1(
        TpapCrypto.hexToBytes("02886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f")
    )!!
    private val N_PT = P256Point.decodeSec1(
        TpapCrypto.hexToBytes("03d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49")
    )!!

    fun deriveCredential(password: String, extraCrypt: JSONObject?): String {
        require(extraCrypt != null) { "Missing TPAP extra_crypt password transform" }
        val kind = extraCrypt.optString("type")
        val params = extraCrypt.optJSONObject("params")
        val passwdId = params?.optInt("passwd_id", -1) ?: -1
        return when {
            kind == "password_shadow" && passwdId == 2 -> TpapCrypto.sha1HexLower(password)
            kind == "password_shadow" && passwdId == 4 -> password
            else -> throw IllegalArgumentException("Unsupported TPAP password transform: $kind / $passwdId")
        }
    }

    fun deriveW0W1(credential: String, salt: ByteArray, iterations: Int): Pair<BigInteger, BigInteger> {
        val key = TpapCrypto.pbkdf2HmacSha256(credential, salt, iterations, 80)
        val w0 = BigInteger(1, key.copyOfRange(0, 40)).mod(P256Point.N)
        val w1 = BigInteger(1, key.copyOfRange(40, 80)).mod(P256Point.N)
        return w0 to w1
    }

    fun prove(
        credential: String,
        salt: ByteArray,
        iterations: Int,
        userRandom: ByteArray,
        deviceRandom: ByteArray,
        deviceShare: ByteArray,
        scalarOverride: BigInteger? = null
    ): Spake2Proof {
        val (w0, w1) = deriveW0W1(credential, salt, iterations)
        val x = scalarOverride?.mod(P256Point.N) ?: generateNonZeroScalar()
        require(x != BigInteger.ZERO) { "SPAKE2+ ephemeral scalar must be non-zero" }

        val context = TpapCrypto.sha256(
            "PAKE V1".toByteArray(StandardCharsets.US_ASCII),
            userRandom,
            deviceRandom
        )

        val sharePoint = P256Point.G * x + M * w0
        val verifierPoint = P256Point.decodeSec1(deviceShare)
            ?: throw IllegalArgumentException("Invalid device share point on P-256")
        val unmasked = verifierPoint - (N_PT * w0)
        val zPoint = unmasked * x
        val vPoint = unmasked * w1
        if (zPoint.isInfinity || vPoint.isInfinity) {
            throw IllegalArgumentException("Degenerate SPAKE2+ shared point")
        }

        val shareBytes = sharePoint.encodeUncompressed()
        val verifierBytes = verifierPoint.encodeUncompressed()

        val transcript = buildTranscript(
            listOf(
                context,
                ByteArray(0),
                ByteArray(0),
                M.encodeUncompressed(),
                N_PT.encodeUncompressed(),
                shareBytes,
                verifierBytes,
                zPoint.encodeUncompressed(),
                vPoint.encodeUncompressed(),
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
        val proverConfirmKey = confirmKeys.copyOfRange(0, 32)
        val verifierConfirmKey = confirmKeys.copyOfRange(32, 64)
        val sharedKey = TpapCrypto.hkdfSha256(
            mainKey,
            ByteArray(0),
            "SharedKey".toByteArray(StandardCharsets.US_ASCII),
            32
        )
        val confirm = TpapCrypto.hmacSha256(proverConfirmKey, verifierBytes)

        return Spake2Proof(
            share = shareBytes,
            confirm = confirm,
            sharedKey = sharedKey,
            verifierConfirmKey = verifierConfirmKey
        )
    }

    internal fun buildTranscript(items: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) {
            val len = item.size.toLong()
            for (shift in 0..56 step 8) {
                out.write(((len ushr shift) and 0xFFL).toInt())
            }
            out.write(item)
        }
        return out.toByteArray()
    }

    private fun generateNonZeroScalar(): BigInteger {
        while (true) {
            val wide = BigInteger(1, TpapCrypto.randomBytes(40)).mod(P256Point.N)
            if (wide != BigInteger.ZERO) return wide
        }
    }
}

/**
 * RFC 3610 AES-128-CCM transport cipher (`t = 16`, `q = 3`, `n = 12`) matching TPAP framing:
 * 4-byte big-endian sequence number + ciphertext + 16-byte authentication tag.
 */
internal class TpapCipher(sharedKey: ByteArray, startSeq: Int) {

    private val key = TpapCrypto.hkdfSha256(
        sharedKey,
        "tp-kdf-salt-aes128-key".toByteArray(StandardCharsets.US_ASCII),
        "tp-kdf-info-aes128-key".toByteArray(StandardCharsets.US_ASCII),
        16
    )
    private val keySpec = SecretKeySpec(key, "AES")
    private val baseNonce = TpapCrypto.hkdfSha256(
        sharedKey,
        "tp-kdf-salt-aes128-iv".toByteArray(StandardCharsets.US_ASCII),
        "tp-kdf-info-aes128-iv".toByteArray(StandardCharsets.US_ASCII),
        12
    )
    private val seqCounter = AtomicInteger(startSeq)

    fun encrypt(plaintext: String): Pair<ByteArray, Int> {
        val seq = seqCounter.getAndIncrement()
        val data = plaintext.toByteArray(StandardCharsets.UTF_8)
        val sealed = aesCcmEncrypt(nonce(seq), data)
        val out = ByteArray(SEQ_LEN + sealed.size)
        writeIntBe(out, 0, seq)
        System.arraycopy(sealed, 0, out, SEQ_LEN, sealed.size)
        return out to seq
    }

    fun decrypt(expectedSeq: Int, body: ByteArray): String {
        if (body.size < SEQ_LEN + TAG_LEN) {
            throw IllegalArgumentException("TPAP response too short: ${body.size} bytes")
        }
        val bodySeq = readIntBe(body, 0)
        if (bodySeq != expectedSeq) {
            throw IllegalStateException("TPAP sequence mismatch: expected $expectedSeq, got $bodySeq")
        }
        val plainBytes = aesCcmDecrypt(nonce(expectedSeq), body.copyOfRange(SEQ_LEN, body.size))
        return String(plainBytes, StandardCharsets.UTF_8)
    }

    private fun nonce(seq: Int): ByteArray {
        val n = ByteArray(12)
        System.arraycopy(baseNonce, 0, n, 0, 8)
        writeIntBe(n, 8, seq)
        return n
    }

    private fun aesCcmEncrypt(nonce: ByteArray, plaintext: ByteArray): ByteArray {
        val ecb = Cipher.getInstance("AES/ECB/NoPadding")
        ecb.init(Cipher.ENCRYPT_MODE, keySpec)

        val rawTag = computeCbcMac(ecb, nonce, plaintext)
        val s0 = ecb.doFinal(counterBlock(nonce, 0))
        val ciphertext = xorWithKeystream(ecb, nonce, plaintext)

        val out = ByteArray(ciphertext.size + TAG_LEN)
        System.arraycopy(ciphertext, 0, out, 0, ciphertext.size)
        for (i in 0 until TAG_LEN) {
            out[ciphertext.size + i] = (rawTag[i].toInt() xor s0[i].toInt()).toByte()
        }
        return out
    }

    private fun aesCcmDecrypt(nonce: ByteArray, sealed: ByteArray): ByteArray {
        if (sealed.size < TAG_LEN) {
            throw IllegalArgumentException("Encrypted TPAP payload shorter than tag")
        }
        val ecb = Cipher.getInstance("AES/ECB/NoPadding")
        ecb.init(Cipher.ENCRYPT_MODE, keySpec)

        val cipherLen = sealed.size - TAG_LEN
        val ciphertext = sealed.copyOfRange(0, cipherLen)
        val receivedTag = sealed.copyOfRange(cipherLen, sealed.size)

        val plaintext = xorWithKeystream(ecb, nonce, ciphertext)
        val expectedRawTag = computeCbcMac(ecb, nonce, plaintext)
        val s0 = ecb.doFinal(counterBlock(nonce, 0))
        val expectedTag = ByteArray(TAG_LEN) { i ->
            (expectedRawTag[i].toInt() xor s0[i].toInt()).toByte()
        }
        if (!MessageDigest.isEqual(expectedTag, receivedTag)) {
            throw SecurityException("TPAP AES-CCM authentication tag mismatch")
        }
        return plaintext
    }

    private fun computeCbcMac(ecb: Cipher, nonce: ByteArray, plaintext: ByteArray): ByteArray {
        // RFC 3610 B0: Flags = ((t - 2) / 2) << 3 | (q - 1) = (7 << 3) | 2 = 0x3A (no AAD).
        val b0 = ByteArray(16)
        b0[0] = 0x3A
        System.arraycopy(nonce, 0, b0, 1, 12)
        val msgLen = plaintext.size
        b0[13] = ((msgLen ushr 16) and 0xFF).toByte()
        b0[14] = ((msgLen ushr 8) and 0xFF).toByte()
        b0[15] = (msgLen and 0xFF).toByte()

        var x = ecb.doFinal(b0)
        var offset = 0
        val block = ByteArray(16)
        while (offset < plaintext.size) {
            block.fill(0)
            val chunk = min(16, plaintext.size - offset)
            for (i in 0 until chunk) {
                block[i] = (x[i].toInt() xor plaintext[offset + i].toInt()).toByte()
            }
            for (i in chunk until 16) {
                block[i] = x[i]
            }
            x = ecb.doFinal(block)
            offset += 16
        }
        return x
    }

    private fun xorWithKeystream(ecb: Cipher, nonce: ByteArray, input: ByteArray): ByteArray {
        val out = ByteArray(input.size)
        var offset = 0
        var counter = 1
        while (offset < input.size) {
            val s = ecb.doFinal(counterBlock(nonce, counter))
            val chunk = min(16, input.size - offset)
            for (i in 0 until chunk) {
                out[offset + i] = (input[offset + i].toInt() xor s[i].toInt()).toByte()
            }
            offset += 16
            counter += 1
        }
        return out
    }

    private fun counterBlock(nonce: ByteArray, counter: Int): ByteArray {
        // RFC 3610 Ai: Flags = q - 1 = 2 (0x02).
        val a = ByteArray(16)
        a[0] = 0x02
        System.arraycopy(nonce, 0, a, 1, 12)
        a[13] = ((counter ushr 16) and 0xFF).toByte()
        a[14] = ((counter ushr 8) and 0xFF).toByte()
        a[15] = (counter and 0xFF).toByte()
        return a
    }

    private fun writeIntBe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }

    private fun readIntBe(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)

    companion object {
        private const val SEQ_LEN = 4
        private const val TAG_LEN = 16
    }
}
