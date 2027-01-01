package com.ljyh.mei.data.network

import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class NeteaseDeviceCipherTest {
    private fun hex(value: String): ByteArray = ByteArray(value.length / 2) {
        ((Character.digit(value[it * 2], 16) shl 4) or Character.digit(value[it * 2 + 1], 16)).toByte()
    }

    @Test
    fun payloadCipherMatchesReferenceVectors() {
        val vectors = JSONArray(
            javaClass.classLoader!!.getResourceAsStream("netease/fp_cipher_vectors.json")!!.bufferedReader().readText(),
        )
        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONArray(i)
            val key = hex(vector.getString(0))
            val plaintext = hex(vector.getString(1))
            val expected = hex(vector.getString(2))
            assertArrayEquals("vector $i", expected, NeteaseDeviceCipher.encrypt(key, plaintext))
        }
    }
}
