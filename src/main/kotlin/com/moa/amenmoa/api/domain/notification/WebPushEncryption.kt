package com.moa.amenmoa.api.domain.notification

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Single-record aes128gcm content coding for Web Push (RFC 8291 and RFC 8188). */
internal object WebPushEncryption {
    private const val recordSize = 4096
    private const val headerSize = 86
    private const val tagSize = 16
    private val curve = ECGenParameterSpec("secp256r1")
    internal val parameters: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
        init(curve)
        getParameterSpec(ECParameterSpec::class.java)
    }
    private val random = SecureRandom()
    private val base64 = Base64.getUrlDecoder()

    fun validate(p256dh: String, auth: String) {
        val point = base64.decode(p256dh)
        require(base64.decode(auth).size == 16)
        // A Web Push subscription uses an uncompressed, on-curve P-256 point.
        val receiver = publicKey(point)
        val prime = (parameters.curve.field as java.security.spec.ECFieldFp).p
        val (x, y) = receiver.w.let { it.affineX to it.affineY }
        require(x < prime && y < prime &&
            y.pow(2).mod(prime) == (x.pow(3) + parameters.curve.a * x + parameters.curve.b).mod(prime))
    }

    fun encrypt(plaintext: ByteArray, p256dh: String, auth: String): ByteArray {
        val sender = KeyPairGenerator.getInstance("EC").run {
            initialize(curve)
            generateKeyPair()
        }
        val salt = ByteArray(16).also(random::nextBytes)
        return seal(plaintext, base64.decode(p256dh), base64.decode(auth), sender, salt)
    }

    internal fun seal(
        plaintext: ByteArray,
        receiverPoint: ByteArray,
        authSecret: ByteArray,
        sender: KeyPair,
        salt: ByteArray,
    ): ByteArray {
        require(plaintext.size <= recordSize - headerSize - tagSize - 1)
        val senderPoint = pointBytes(sender.public as ECPublicKey)
        val sharedSecret = KeyAgreement.getInstance("ECDH").run {
            init(sender.private)
            doPhase(publicKey(receiverPoint), true)
            generateSecret()
        }
        val ikm = expand(hmac(authSecret, sharedSecret), "WebPush: info\u0000".toByteArray() + receiverPoint + senderPoint, 32)
        val prk = hmac(salt, ikm)
        val key = expand(prk, "Content-Encoding: aes128gcm\u0000".toByteArray(), 16)
        val nonce = expand(prk, "Content-Encoding: nonce\u0000".toByteArray(), 12)

        val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(tagSize * 8, nonce))
            doFinal(plaintext + 2.toByte()) // Final-record padding delimiter.
        }
        return ByteBuffer.allocate(headerSize + ciphertext.size)
            .put(salt).putInt(recordSize).put(senderPoint.size.toByte()).put(senderPoint).put(ciphertext).array()
    }

    fun pointBytes(key: ECPublicKey): ByteArray =
        byteArrayOf(4) + coordinate(key.w.affineX) + coordinate(key.w.affineY)

    private fun coordinate(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        val size = minOf(bytes.size, 32)
        return ByteArray(32).also { bytes.copyInto(it, 32 - size, bytes.size - size) }
    }

    internal fun publicKey(point: ByteArray): ECPublicKey {
        require(point.size == 65 && point[0] == 4.toByte())
        val x = BigInteger(1, point.copyOfRange(1, 33))
        val y = BigInteger(1, point.copyOfRange(33, 65))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), parameters)) as ECPublicKey
    }

    private fun hmac(key: ByteArray, input: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(input)
        }

    private fun expand(prk: ByteArray, info: ByteArray, size: Int): ByteArray =
        hmac(prk, info + 1.toByte()).copyOf(size)
}
