package com.ljyh.mei.data.network

import java.io.ByteArrayOutputStream
import java.security.Key
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.interfaces.RSAKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import org.json.JSONObject

/** The URS wire format recovered from the reference client: RSA + SM4, p1/p2 headers. */
internal class NeteaseUrsCrypto {
    private val serverKey: Key = KeyFactory.getInstance("RSA")
        .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(SERVER_PUBLIC_KEY)))
    private val clientKey: Key = KeyFactory.getInstance("RSA")
        .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(CLIENT_PRIVATE_KEY)))

    // MD5(UPPER_HEX(MD5(official signing certificate)) + "!#Urs_Salt#!"), as produced by the reference signature helper.
    private val packageDigest = ByteArray(PACKAGE_SIGNATURE.length / 2) { PACKAGE_SIGNATURE.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // The SDK serializes all high nibbles before all low nibbles (not ordinary hex).
    val packageSignature: String = packageDigest.joinToString("") { "%X".format(it.toInt() shr 4 and 15) } +
        packageDigest.joinToString("") { "%X".format(it.toInt() and 15) }

    fun encryptHeaders(parameters: JSONObject): Map<String, String> {
        val random = SecureRandom()
        val key = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(16).also(random::nextBytes)
        val keys = JSONObject().put("smkey", key.toHex()).put("smIv", iv.toHex())
        val encryptedKeys = Base64.getEncoder()
            .encodeToString(rsa(Cipher.ENCRYPT_MODE, serverKey, keys.toString().toByteArray(Charsets.UTF_8)))
        return mapOf(
            "p1" to sm4(Cipher.ENCRYPT_MODE, key, iv, parameters.toString().toByteArray(Charsets.UTF_8)).toHex(),
            "p2" to encryptedKeys.toByteArray(Charsets.UTF_8).toHex().uppercase(),
        )
    }

    fun decryptResponse(response: JSONObject): JSONObject {
        val data = response.opt("data")
        if (data == null || data == JSONObject.NULL) return JSONObject()
        if (data is String && data.isBlank()) return JSONObject()
        if (!response.optBoolean("enc")) return data as? JSONObject ?: JSONObject(data.toString())
        val rawKey = response.optString("key")
        val rawIv = response.optString("iv")
        if (rawKey.isBlank() || rawIv.isBlank()) return JSONObject()
        val key = rsa(Cipher.DECRYPT_MODE, clientKey, Base64.getDecoder().decode(rawKey))
            .toString(Charsets.UTF_8).fromHex()
        val iv = rsa(Cipher.DECRYPT_MODE, clientKey, Base64.getDecoder().decode(rawIv))
            .toString(Charsets.UTF_8).fromHex()
        val plaintext = sm4(Cipher.DECRYPT_MODE, key, iv, data.toString().fromHex()).toString(Charsets.UTF_8)
        return if (plaintext.isBlank()) JSONObject() else JSONObject(plaintext)
    }

    private fun rsa(mode: Int, key: Key, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(mode, key)
        val block = (key as RSAKey).modulus.bitLength() / 8 - if (mode == Cipher.ENCRYPT_MODE) 11 else 0
        return ByteArrayOutputStream().use { out ->
            var position = 0
            while (position < data.size) {
                val count = minOf(block, data.size - position)
                out.write(cipher.doFinal(data, position, count))
                position += count
            }
            out.toByteArray()
        }
    }

    private fun sm4(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        return NeteaseUrsSm4.transform(mode == Cipher.ENCRYPT_MODE, key, iv, data)
    }

    companion object {
        private const val SERVER_PUBLIC_KEY =
            "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCQYeknUCOXSFVS4JnIUVdWdxbZkT9tQtvEgAhqx0qnFpMrza/pAyco" +
                "vNplyqt3LS1o0crhThrdaWU8AFabsUkR/D60kUv6kapI81JSNa4NkHtqp3c9LMXvn0xZtiok9kMAOuBaCtXl/T4boXY4" +
                "ulCFbMLc7b1cjpqiT/CKcSHA0wIDAQAB"
        private const val CLIENT_PRIVATE_KEY =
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
        private const val PACKAGE_SIGNATURE = "ECDF8B80EE9B76EB0581533B2A406CE0"
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
internal fun String.fromHex(): ByteArray {
    require(length % 2 == 0) { "Invalid encrypted URS response" }
    return ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
