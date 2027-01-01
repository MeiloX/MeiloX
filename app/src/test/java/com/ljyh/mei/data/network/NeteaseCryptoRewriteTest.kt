package com.ljyh.mei.data.network

import java.security.KeyFactory
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseCryptoRewriteTest {
    private fun unwrap(seed: ByteArray): ByteArray =
        ByteArray(seed.size) { (seed[it].toInt() xor (it + 0xe2)).toByte() }

    @Test
    fun caesarsonEnvelopeDecryptsWithReferenceKey() {
        val value = """{"ydid":"OlPfoKqdjEdAAREAQAedGPEC8xgfF9iN"}"""
        val envelope = Base64.getDecoder().decode(NeteaseCaesarson.encrypt(value))
        assertEquals("CSJM", envelope.copyOfRange(0, 4).toString(Charsets.US_ASCII))
        assertTrue(envelope[4].toInt() == 0x09 && envelope[5].toInt() == 0x01 && envelope[6].toInt() == 0x0c && envelope[7].toInt() == 0)
        val length = (envelope[8 + 12].toInt() and 255) or ((envelope[9 + 12].toInt() and 255) shl 8) or
            ((envelope[10 + 12].toInt() and 255) shl 16) or ((envelope[11 + 12].toInt() and 255) shl 24)
        assertEquals(value.length + 16, length)
        assertEquals(24 + length, envelope.size)
        val key = unwrap(byteArrayOf(0x11, 0x87.toByte(), 0xb8.toByte(), 0x26, 0x3d, 0x84.toByte(), 0x46, 0xb1.toByte(), 0xc2.toByte(), 0x79, 0xba.toByte(), 0xff.toByte(), 0xaf.toByte(), 0xc2.toByte(), 0x16, 0x28))
        val aad = unwrap(byteArrayOf(0x9f.toByte(), 0xf7.toByte(), 0xd2.toByte(), 0x7e, 0xbf.toByte(), 0x38, 0x8a.toByte(), 0xa3.toByte()))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, envelope.copyOfRange(8, 20)))
        cipher.updateAAD(aad)
        assertEquals(value, cipher.doFinal(envelope, 24, length).toString(Charsets.UTF_8))
    }

    @Test
    fun ursHeadersHaveReferenceShape() {
        val crypto = NeteaseUrsCrypto()
        assertEquals("ED88E97E0853246ECFB0EB6B513BA0C0", crypto.packageSignature)
        val parameters = JSONObject().put("packageSign", crypto.packageSignature).put("time", 1700000000000L)
        val headers = crypto.encryptHeaders(parameters)
        // p2 = HEX(base64(RSA-PKCS1(server public, JSON{smkey,smIv}))); p1 = HEX(SM4-CBC(parameters))
        val p2Base64 = headers["p2"]!!.fromHex().toString(Charsets.UTF_8)
        val decoded = Base64.getDecoder().decode(p2Base64)
        assertEquals(128, decoded.size)
        assertEquals(p2Base64, Base64.getEncoder().encodeToString(decoded))
        val p1 = headers["p1"]!!.fromHex()
        assertEquals(0, p1.size % 16)
        assertTrue(p1.size > parameters.toString().toByteArray().size)
    }

    @Test
    fun ursResponseDecryptsWithClientPrivateKey() {
        val crypto = NeteaseUrsCrypto()
        val factory = KeyFactory.getInstance("RSA")
        val clientPrivate = factory.generatePrivate(java.security.spec.PKCS8EncodedKeySpec(Base64.getDecoder().decode(CLIENT_PRIVATE_KEY_FOR_TEST)))
        val crt = clientPrivate as RSAPrivateCrtKey
        val clientPublic = factory.generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent))
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (it + 16).toByte() }
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        fun wrap(value: ByteArray): String {
            cipher.init(Cipher.ENCRYPT_MODE, clientPublic)
            return Base64.getEncoder().encodeToString(cipher.doFinal(value))
        }
        val payload = """{"uid":123,"nick":"测","ok":true}"""
        val response = JSONObject()
            .put("enc", true)
            .put("key", wrap(key.toHex().toByteArray()))
            .put("iv", wrap(iv.toHex().toByteArray()))
            .put("data", NeteaseUrsSm4.transform(true, key, iv, payload.toByteArray()).toHex())
        val decrypted = crypto.decryptResponse(response)
        assertEquals(123, decrypted.getInt("uid"))
        assertEquals("测", decrypted.getString("nick"))
        assertEquals(true, decrypted.getBoolean("ok"))
    }

    companion object {
        // Reference material, duplicated on purpose so the test does not read the production constants.
        private const val CLIENT_PRIVATE_KEY_FOR_TEST =
            "MIICdgIBADANBgkqhkiG9w0BAQEFAASCAmAwggJcAgEAAoGBALn1Fjq5lZbfi7Fvs+JmaxU3RdrWOcC681lrA1UPz6ks" +
                "4fJ/ngXShDIMnNP59eZVlEE1HxUnKHuCgn4nYzDBwm8aLezYY4XR3eGK699acO80nh/07hP/IK6OkrjW8sly7RxN4dYz" +
                "v4Itvz01LzEfEjwXFVg6+p7i3SoZfH5eVruLAgMBAAECgYAaXwVuAo+SO9WFrj+mZbvd4F7JsAO0r05/acupLnrWlQTd" +
                "7PcuADK7HkrHTPVwWsaRkMT9rPXyvglfdpp8eZ3nAXjiYGHXODkU/XDFslE3Fd2p9IcL2jQ3QzabPxsODtRUsHfR0+G+" +
                "aZ35QUk7z1CYD/MIPgxnDpG3NhwwMCVIIQJBAO+3R00A4YklyThtsXBg1swftn2t2XA/Kf8zylq+5YrrNJOd5ytJbn9L" +
                "T3sL/rbKtyHMCv9mO9AEDvH5sCDYV+MCQQDGlu7jd5Yt7/osivvc+0m9CQWHTzPbnlLUgvKDvdte4SPrD3sF8F31nhpe" +
                "rQAKZWUaADFiA6MPhXyOmX6ETE45AkA4sdQ/NhIhabppiigJOB4VMPrsRo3Cqm24Wftl8vg/HtnUf+gIqNllad5mb7PS" +
                "b6dYavW+6eMDk7IlMLSjUAeZAkBg4l/Xf484CBzQQFoR/FKEM/OLiNtu6LXWUbBJD4YHquUgF6RYSGU+oAyTZelgKQmC" +
                "/tcYz1dtCh2zYDU2DBgZAkEAyNjYkQ2XXcJ3m0kfBWEf8GFJAYbOUhFOwCyQRAaE4q7gwroeujKhjvDEXuoMmzaPhZRR" +
                "J8SOWijSY0oObxsKGw=="
    }
}
