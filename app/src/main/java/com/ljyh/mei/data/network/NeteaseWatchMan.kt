package com.ljyh.mei.data.network

import android.content.Context
import java.util.Base64
import java.math.BigInteger
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

/**
 * Pure re-implementation of the NetEase anti-cheat handshake that used to be provided by the
 * vendor `WatchMan` runtime (libnetmobsec): the /v2/m/b device registration exchange, the
 * per-request anti-cheat token and the server issued device id.
 */
internal class NeteaseWatchMan internal constructor(
    private val store: Store,
    private val transport: Transport,
    private val collector: Collector,
) {
    constructor(
        context: Context,
        transport: Transport,
        collector: Collector,
    ) : this(SharedPreferencesStore(context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)), transport, collector)

    internal interface Store {
        fun get(key: String): String
        fun put(entries: Map<String, String>)
    }

    private class SharedPreferencesStore(private val preferences: android.content.SharedPreferences) : Store {
        override fun get(key: String): String = preferences.getString(key, "").orEmpty()
        override fun put(entries: Map<String, String>) {
            preferences.edit().apply { entries.forEach { (k, v) -> putString(k, v) } }.apply()
        }
    }

    private var initialized = false
    private var seq = 0
    private var clockOffset = 0L

    val deviceId: String get() = store.get("DI")

    val trackId: String get() = store.get("A")

    fun setServerTrackId(trackId: String) {
        store.put(mapOf("A" to trackId))
    }

    /** Mirrors WatchMan.getToken(timeoutMs): one registration exchange, then a bound token. */
    @Synchronized
    fun token(timeoutMs: Int, businessId: String, customTrackId: String): String {
        initialize(businessId, customTrackId)
        val initialNonce = nonce()
        val wait = if (timeoutMs >= 100) timeoutMs.coerceAtMost(10_000) else timeoutMs
        val (accepted, acceptedNonce) = exchange(initialNonce, nonce(), wait, businessId, customTrackId)
        return checkToken(store.get("D"), acceptedNonce, !accepted)
    }

    /** Mirrors WatchMan initialization: the remote configuration, then the first device data exchange. */
    private fun initialize(businessId: String, customTrackId: String) {
        if (initialized) return
        val query = "pn=$businessId"
        val primary = "https://ac.dun.163yun.com/v2/config/android?$query"
        val configuration = get(primary, 3000)
        val code = acceptConfiguration(configuration)
        if (configuration != null && code == 420) acceptConfiguration(get(primary, 3000))
        if (configuration == null) acceptConfiguration(get("https://ac.dun.163.com/v2/config/android?$query", 3000))

        val timeout = 10_000
        val url = store.get("DU").ifEmpty { DEVICE_DATA_HOST }
        val response = post(url, registrationPlaintext("", businessId, customTrackId), timeout)
        val registered = if (response != null) {
            accept(response) == 200 || accept(post(url, registrationPlaintext("", businessId, customTrackId), 3000)) == 200
        } else {
            accept(post(DEVICE_DATA_FALLBACK_HOST, registrationPlaintext("", businessId, customTrackId), 3000)) == 200
        }
        if (registered) {
            initialized = true
        }
    }

    private fun acceptConfiguration(response: JSONObject?): Int {
        if (response == null) return 0
        val code = response.optInt("code", -1)
        if (code != 200) return code
        val encoded = response.optString("result")
        if (encoded.isEmpty()) return code
        val result = runCatching { JSONObject(decodeConfiguration(encoded)) }.getOrNull() ?: return -1
        val updates = linkedMapOf<String, String>()
        listOf("dcu" to "DU", "bcu" to "BU").forEach { (key, preference) ->
            val host = result.optString(key).let { if (it.startsWith("ac")) "https://$it" else it }
            if (host.isNotEmpty()) updates[preference] = host
        }
        if (updates.isNotEmpty()) store.put(updates)
        return code
    }

    /** Configuration payloads are hex text, negated and then XORed with the static key. */
    private fun decodeConfiguration(hex: String): String {
        val key = byteArrayOf(31, 125, -12, 60, 32, 48)
        return ByteArray(hex.length / 2) { index ->
            val value = hex.substring(index * 2, index * 2 + 2).toInt(16)
            ((key[index % key.size].toInt() xor (0 - value))).toByte()
        }.toString(Charsets.UTF_8)
    }

    private fun get(url: String, timeoutMs: Int): JSONObject? {
        val response = transport.get(url, timeoutMs)
        return if (response.first == 200) runCatching { JSONObject(response.second) }.getOrNull() else null
    }

    private fun exchange(nonce: String, extra: String, timeoutMs: Int, businessId: String, customTrackId: String): Pair<Boolean, String> {
        val primary = store.get("BU")
        val response = post(primary.ifEmpty { DEFAULT_HOST }, plaintext(nonce, extra, businessId, customTrackId), timeoutMs)
            ?: post(DEFAULT_HOST, plaintext(nonce, extra, businessId, customTrackId), timeoutMs)
        val code = accept(response)
        if (code != 420) return (code == 200) to nonce
        val retryNonce = nonce()
        val retryAccepted = accept(post(primary.ifEmpty { DEFAULT_HOST }, plaintext(retryNonce, nonce(), businessId, customTrackId), timeoutMs)) == 200
        return retryAccepted to retryNonce
    }

    private fun accept(response: JSONObject?): Int {
        if (response == null) return -1
        val code = response.optInt("code", -1)
        val result = response.optJSONObject("result")
        val tid = result?.optString("tid").orEmpty()
        val timestamp = result?.optString("timestamp").orEmpty()
        val dt = if (result?.has("dt") == true) result.optString("dt") else ""
        val ni = if (result?.has("ni") == true) result.optString("ni") else ""
        val di = if (result?.has("di") == true) result.optString("di") else ""
        if (code == 200) {
            val updates = linkedMapOf<String, String>()
            if (tid.isNotEmpty()) updates["A"] = tid
            if (dt.isNotEmpty()) updates["D"] = dt
            if (ni.isNotEmpty()) updates["I"] = ni
            if (di.isNotEmpty()) updates["DI"] = di
            if (updates.isNotEmpty()) store.put(updates)
        } else if (code == 420 && timestamp.isNotEmpty()) {
            val server = (timestamp.toLongOrNull() ?: 0L) / 1000
            if (server != 0L) clockOffset = System.currentTimeMillis() / 1000 - server
        }
        return code
    }

    private fun post(url: String, payload: String, timeoutMs: Int): JSONObject? {
        if (payload.isEmpty()) return null
        // The wire body is the encrypted envelope: the AES-encrypted payload and the RSA-wrapped key, as cJSON text.
        val (rdata, rk) = encrypt(payload, System.currentTimeMillis() / 1000)
        val envelope = cJSON(mapOf("rdata" to rdata, "rk" to rk))
        val response = transport.post(url, "d=" + URLEncoder.encode(envelope, Charsets.UTF_8.name()), timeoutMs)
        val code = response.first
        val body = response.second
        return if (code == 200) runCatching { JSONObject(body) }.getOrNull() else null
    }

    // ---- payload -------------------------------------------------------------------------------------------------

    /** Payload of the token exchange (/v2/m/b): the request arguments, then the device facts. */
    private fun plaintext(nonce: String, extra: String, businessId: String, customTrackId: String): String {
        val fields = linkedMapOf<String, Any>(
            "0" to SDK_REQUEST_CODE,
            "1" to SDK_VERSION,
            "2" to "",
            "3" to extra,
            "4" to UUID.randomUUID().toString().replace("-", ""),
            "5" to seconds(),
            "6" to seq++.toString(),
            "7" to nonce,
            "8" to store.get("D"),
            "9" to businessId,
            "10" to customTrackId,
        )
        fields.putAll(collector.collect())
        return cJSON(fields)
    }

    /** Payload of the device registration (/v2/m/d): its own argument order and a different, larger set of device facts. */
    private fun registrationPlaintext(extra: String, businessId: String, customTrackId: String): String {
        val fields = linkedMapOf<String, Any>(
            "0" to SDK_REQUEST_CODE,
            "1" to SDK_VERSION,
            "2" to "",
            "3" to "",
            "4" to UUID.randomUUID().toString().replace("-", ""),
            "5" to seconds(),
            "6" to seq++.toString(),
            "7" to "",
            "8" to store.get("D"),
            "9" to businessId,
            "10" to customTrackId,
            "ch" to collector.channel,
        )
        fields.putAll(collector.collectRegistration())
        fields["d"] = registrationDigest(fields["I"] as String)
        return cJSON(fields)
    }

    /**
     * The device ID derived from the registration identity: MD5 of the identity, each 32-bit word of the state
     * rotated left by one bit, written little-endian as lowercase hex. The server answers a registration with
     * exactly this value when it matches the identity sent in "I".
     */
    private fun registrationDigest(identity: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(identity.toByteArray(Charsets.US_ASCII))
        return ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN).let { buffer ->
            (0 until 4).joinToString("") {
                Integer.rotateLeft(buffer.int, 1).toBytes().joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
            }
        }
    }

    private fun Int.toBytes(): ByteArray = byteArrayOf(toByte(), (this ushr 8).toByte(), (this ushr 16).toByte(), (this ushr 24).toByte())

    private fun seconds(): String = (System.currentTimeMillis() / 1000 - clockOffset).toString()

    private fun nonce(): String {
        val now = ByteArray(8)
        var clock = System.currentTimeMillis()
        var random = UUID.randomUUID().leastSignificantBits
        val least = ByteArray(8)
        for (i in 7 downTo 0) {
            now[i] = (clock and 0xFF).toByte()
            clock = clock ushr 8
            least[i] = (random and 0xFF).toByte()
            random = random ushr 8
        }
        val mixed = interleave(now, least)
        val material = mixed + NONCE_SALT.toByteArray()
        val digest = MessageDigest.getInstance("MD5").digest(material)
        return Base64.getEncoder().encodeToString(digest.copyOfRange(0, 8) + mixed)
    }

    private fun interleave(a: ByteArray, b: ByteArray): ByteArray {
        val out = ByteArray(16)
        for (i in 0 until 8) {
            val a3 = a[i].toInt()
            val b2 = b[i].toInt()
            out[i * 2] = ((a3 and 128) or ((b2 and 128) ushr 1) or ((b2 and 16) ushr 4) or ((b2 and 32) ushr 3) or
                ((b2 and 64) ushr 2) or ((a3 and 16) ushr 3) or ((a3 and 32) ushr 2) or ((a3 and 64) ushr 1) or out[i * 2].toInt()).toByte()
            out[i * 2 + 1] = (((a3 and 8) shl 4) or ((b2 and 8) shl 3) or (b2 and 1) or ((b2 and 2) shl 1) or
                ((b2 and 4) shl 2) or ((a3 and 1) shl 1) or ((a3 and 2) shl 2) or ((a3 and 4) shl 3) or out[i * 2].toInt()).toByte()
        }
        return out
    }

    // ---- token -------------------------------------------------------------------------------------------------

    fun checkToken(deviceToken: String, nonce: String, stale: Boolean): String {
        val token = JSONObject()
            .put("r", 5)
            .put("d", deviceToken)
            .put("b", nonce)
        if (stale || deviceToken.isEmpty()) {
            token.put("t", TokenHash.of("5$deviceToken$nonce$TOKEN_SALT"))
        }
        return TokenHash.encode(token.toString())
    }

    private object TokenHash {
        private val mask = intArrayOf(31, 125, -12, 60, 32, 48)
        private val hex = "0123456789abcdef".toCharArray()

        fun of(text: String): String = encodeHex(MessageDigest.getInstance("MD5").digest(text.toByteArray()))

        fun encode(text: String): String = encodeHex(text.toByteArray(Charsets.UTF_8))

        private fun encodeHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val value = -(mask[i % 6] xor bytes[i].toInt())
                out[i * 2] = hex[(value ushr 4) and 15]
                out[i * 2 + 1] = hex[value and 15]
            }
            return String(out)
        }
    }

    // ---- encryption ---------------------------------------------------------------------------------------------

    fun encrypt(plaintext: String, seed: Long): Pair<String, String> {
        val random = BionicRandom(seed)
        val key = ByteArray(16) { ALPHABET[random.next() % ALPHABET.length].code.toByte() }
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val rdata = cipher.doFinal(plaintext.toByteArray())
        val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        rsa.init(Cipher.ENCRYPT_MODE, publicKey())
        val rk = rsa.doFinal(key)
        return Base64.getEncoder().encodeToString(rdata) to Base64.getEncoder().encodeToString(rk)
    }

    private class BionicRandom(seed: Long) {
        private var state = ((seed shl 16) or 0x330E) and 0xFFFFFFFFFFFFL

        fun next(): Int {
            state = (0x5DEECE66DL * state + 0xB) and 0xFFFFFFFFFFFFL
            return ((state ushr 17) and 0x7FFFFFFF).toInt()
        }
    }

    private fun publicKey(): RSAPublicKey {
        val modulus = BigInteger(RSA_MODULUS, 16)
        return KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, BigInteger.valueOf(65537))) as RSAPublicKey
    }

    // ---- cJSON text format --------------------------------------------------------------------------------------

    private fun cJSON(fields: Map<String, Any>): String {
        val text = StringBuilder("{\n")
        val keys = fields.keys.sortedWith { a, b -> strcmp(a, b) }
        keys.forEachIndexed { index, key ->
            val value = fields.getValue(key)
            text.append('\t').append(quoted(key)).append(" : ")
            when (value) {
                is Map<*, *> -> text.append("\n\t{\n").append("\t\t\"sw\" : ").append(value["sw"]).append("\n\t}")
                is String -> text.append(quoted(value))
                is Boolean -> text.append(value)
                else -> text.append(value)
            }
            text.append(if (index == keys.lastIndex) "\n" else ",\n")
        }
        return text.append("}\n").toString()
    }

    private fun strcmp(a: String, b: String): Int {
        val x = a.toByteArray()
        val y = b.toByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val diff = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return x.size - y.size
    }

    private fun quoted(value: String): String {
        val out = StringBuilder("\"")
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch < ' ') out.append(String.format("\\u%04x", ch.code)) else out.append(ch)
            }
        }
        return out.append('"').toString()
    }

    /** Device facts the original runtime gathered natively; supplied by the host. */
    interface Collector {
        /** The channel the runtime is configured with (fact "ch"). */
        val channel: String

        fun collect(): Map<String, Any>

        /** Device facts of the registration payload (/v2/m/d). */
        fun collectRegistration(): Map<String, Any>
    }

    interface Transport {
        fun get(url: String, timeoutMs: Int): Pair<Int, String>
        fun post(url: String, body: String, timeoutMs: Int): Pair<Int, String>
    }

    companion object {
        const val PREFERENCES_NAME = "_set_default_value_nec_"
        const val SDK_REQUEST_CODE = "200"
        const val SDK_VERSION = "A4.4.7.16"
        const val DEFAULT_HOST = "https://ac.dun.163.com/v2/m/b"
        const val DEVICE_DATA_HOST = "https://ac.dun.163.com/v2/m/d"
        const val DEVICE_DATA_FALLBACK_HOST = "https://ac.dun.163yun.com/v2/m/d"
        private const val NONCE_SALT = "7pNRBg3m2HgFFIuxSjcxnlGvyRGAnrBY"
        private const val TOKEN_SALT = "mvcgwOjB5yIpKyKGbqbmp7w3PBjknDGx"
        private const val ALPHABET =
            "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ`~!@#$%^&*()-_=+|[]{};:'\",.<>/?"
        /** The modulus the original runtime actually uses; the other 1024-bit number in its data section is never read. */
        private const val RSA_MODULUS =
            "b4bd599215c5b62e4efd19ecf5380f7b3c16fe805e2fcc6ca88d3827805f7ea910c608985a78019234231dd649d" +
                "89a6ebf0d6f0980b4cf4554bb759b2f1ce7dbe30750adeca5626bd02491e12070803a7cac74f5a58053ab202533a5e" +
                "16fdf82fd2e26699992a25dee91b8df9e4aed7120adb3aefc2d25f956fc001f753ffeb3"
    }
}
