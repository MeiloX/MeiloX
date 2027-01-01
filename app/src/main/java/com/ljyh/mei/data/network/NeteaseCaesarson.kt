package com.ljyh.mei.data.network

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** CloudMusic "caesarson" device-info cookie cipher: AES-128-GCM inside a `CSJM` envelope. */
internal object NeteaseCaesarson {
    private const val KEY_OFFSET = 0xe2
    private val KEY_SEED = byteArrayOf(
        0x11, 0x87.toByte(), 0xb8.toByte(), 0x26, 0x3d, 0x84.toByte(), 0x46, 0xb1.toByte(),
        0xc2.toByte(), 0x79, 0xba.toByte(), 0xff.toByte(), 0xaf.toByte(), 0xc2.toByte(), 0x16, 0x28,
    )
    private val AAD_SEED = byteArrayOf(0x9f.toByte(), 0xf7.toByte(), 0xd2.toByte(), 0x7e, 0xbf.toByte(), 0x38, 0x8a.toByte(), 0xa3.toByte())

    // The SDK unwraps both the key and the AAD with the same byte-wise offset.
    private val key: ByteArray = ByteArray(KEY_SEED.size) { (KEY_SEED[it].toInt() xor (it + KEY_OFFSET)).toByte() }
    private val aad: ByteArray = ByteArray(AAD_SEED.size) { (AAD_SEED[it].toInt() xor (it + KEY_OFFSET)).toByte() }
    private val random = SecureRandom()

    fun encrypt(value: String): String {
        val plaintext = value.toByteArray(Charsets.UTF_8)
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val sealed = cipher.doFinal(plaintext)
        val envelope = ByteBuffer.allocate(24 + sealed.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf('C'.code.toByte(), 'S'.code.toByte(), 'J'.code.toByte(), 'M'.code.toByte()))
            .put(byteArrayOf(0x09, 0x01, 0x0c, 0x00))
            .put(nonce)
            .putInt(plaintext.size + 16)
            .put(sealed)
        return Base64.getEncoder().encodeToString(envelope.array())
    }
}
