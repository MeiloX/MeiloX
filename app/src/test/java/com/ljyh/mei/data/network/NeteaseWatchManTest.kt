package com.ljyh.mei.data.network

import com.google.gson.JsonParser
import com.ljyh.mei.source.shared.SourceLoginCaptchaRequiredException
import com.ljyh.mei.source.shared.SourceLoginRejectedException
import com.ljyh.mei.source.shared.requireSourceLoginAuthenticated
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseWatchManTest {
    private class MemoryStore : NeteaseWatchMan.Store {
        val values = linkedMapOf<String, String>()
        override fun get(key: String): String = values[key].orEmpty()
        override fun put(entries: Map<String, String>) { values.putAll(entries) }
    }

    private val fakeCollector = object : NeteaseWatchMan.Collector {
        override val channel: String = "test"
        override fun collect(): Map<String, Any> = mapOf("r" to 0)
        override fun collectRegistration(): Map<String, Any> = mapOf("I" to "0123456789abcdef", "r" to 0)
    }

    @Test
    fun retryOn420UsesAcceptedRetryNonceAndRecoversFromInitFailure() {
        val store = MemoryStore()
        var configCalls = 0
        var regCalls = 0
        var exchangeCalls = 0
        val transport = object : NeteaseWatchMan.Transport {
            override fun get(url: String, timeoutMs: Int): Pair<Int, String> {
                configCalls++
                return if (configCalls == 1) 200 to """{"code":500,"result":""}""" else 200 to """{"code":200,"result":""}"""
            }

            override fun post(url: String, body: String, timeoutMs: Int): Pair<Int, String> {
                if (url.endsWith("/v2/m/d")) {
                    regCalls++
                    if (regCalls <= 2) return 500 to ""
                    return 200 to """{"code":200,"result":{"di":"server-di","dt":"server-dt"}}"""
                }
                exchangeCalls++
                return when (exchangeCalls) {
                    1 -> 500 to ""
                    2 -> 500 to ""
                    3 -> 200 to """{"code":420,"result":{"timestamp":"1700000000000"}}"""
                    else -> 200 to """{"code":200,"result":{"dt":"fresh-dt","tid":"tid-1"}}"""
                }
            }
        }

        val watchMan = NeteaseWatchMan(store, transport, fakeCollector)
        val firstToken = watchMan.token(1000, "biz", "track")
        assertTrue(firstToken.isNotBlank())
        assertEquals("", watchMan.deviceId)

        val secondToken = watchMan.token(1000, "biz", "track")
        assertEquals("server-di", watchMan.deviceId)
        assertEquals("tid-1", watchMan.trackId)
        assertNotEquals(firstToken, secondToken)
        val mask = byteArrayOf(31, 125, -12, 60, 32, 48)
        val decodedJson = ByteArray(secondToken.length / 2) { idx ->
            val v = secondToken.substring(idx * 2, idx * 2 + 2).toInt(16)
            (mask[idx % mask.size].toInt() xor (0 - v)).toByte()
        }.toString(Charsets.UTF_8)
        val decoded = JSONObject(decodedJson)
        assertEquals(5, decoded.getInt("r"))
        assertEquals("fresh-dt", decoded.optString("d"))
        assertFalse(decoded.optString("b").isBlank())
        assertFalse(decoded.has("t"))
    }

    @Test
    fun captchaRequiredExceptionPreservesRejectionMessageForSmsFallback() {
        val payload = JsonParser.parseString("""{"status":"rejected","message":"Need verification","captchaRequired":true}""")
        val thrown = runCatching { requireSourceLoginAuthenticated(payload) }.exceptionOrNull()
        assertTrue(thrown is SourceLoginCaptchaRequiredException)
        assertTrue(thrown is SourceLoginRejectedException)
        assertEquals("Need verification", (thrown as SourceLoginRejectedException).displayMessage)
    }
}
