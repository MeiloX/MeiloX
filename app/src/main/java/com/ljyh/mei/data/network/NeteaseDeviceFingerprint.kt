package com.ljyh.mei.data.network

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import org.json.JSONObject

/** Device fingerprint registration that used to be provided by the vendor `NEDevice` runtime (libnesdk). */
internal class NeteaseDeviceFingerprint(private val transport: Transport) {
    interface Transport {
        fun upload(body: ByteArray): String
    }

    data class Registration(val token: String, val registered: Boolean)

    /** Mirrors NEDevice.init() followed by getToken(): one upload, the server token is the device token. */
    fun register(productId: String, collector: NeteaseDeviceCollector): Registration {
        // A registration is made once; sending the same session again is refused as a replay.
        collector.registeredToken()?.let { return Registration(it, registered = true) }
        // Without a usable token the earlier session is of no use, and presenting it again is refused as a replay.
        collector.forgetRegistration()
        val plaintext = protobuf(collector.collect(productId))
        val key = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val blob = protobuf(
            linkedMapOf(
                1 to UPLOAD_ID.toByteArray(),
                2 to Base64.encode(key, Base64.NO_WRAP),
                3 to NeteaseDeviceCipher.encrypt(key, plaintext),
                4 to 4,
                6 to 2701,
                7 to 1,
            ),
            zigzag = false,
        )
        val response = transport.upload(blob)
        if (response.isEmpty()) {
            return Registration(
                token = Base64.encodeToString(blob, Base64.NO_WRAP or Base64.URL_SAFE),
                registered = false,
            )
        }
        val result = JSONObject(response)
        if (result.getInt("code") != 200) error("Device token request failed (${result.getInt("code")})")
        val data = result.getJSONObject("data")
        val token = data.getString("dt")
        collector.storeRegistration(data.getString("si"), token, data.getLong("st"), data.getLong("et"))
        return Registration(token = token, registered = true)
    }

    companion object {
        private const val UPLOAD_ID = "2cda993256cc4023b58c3d3235ebe843"

        /** Fields in ascending order: bytes as length-delimited strings, integers as varints (zero omitted). */
        fun protobuf(fields: Map<Int, Any>, zigzag: Boolean = true): ByteArray {
            val out = ByteArrayOutputStream()
            fields.keys.sorted().forEach { field ->
                val tag = (field shl 3)
                when (val value = fields.getValue(field)) {
                    is Int -> if (value != 0) {
                        varint(out, tag.toLong())
                        varint(out, encoded(field, value.toLong(), zigzag))
                    }
                    is Long -> if (value != 0L) {
                        varint(out, tag.toLong())
                        varint(out, encoded(field, value, zigzag))
                    }
                    is ByteArray -> {
                        varint(out, (tag or 2).toLong())
                        varint(out, value.size.toLong())
                        out.write(value)
                    }
                    is Iterable<*> -> value.forEach { element ->
                        val bytes = element as ByteArray
                        varint(out, (tag or 2).toLong())
                        varint(out, bytes.size.toLong())
                        out.write(bytes)
                    }
                    else -> throw IllegalArgumentException("Unsupported field type: ${value.javaClass}")
                }
            }
            return out.toByteArray()
        }

        /** The device payload zig-zags only these clock and counter fields (as the original capture shows); the others are written as plain varints. */
        internal val ZIGZAG_FIELDS = setOf(11, 12, 112, 130, 175, 191, 252, 253, 254, 269)

        private fun encoded(field: Int, value: Long, zigzag: Boolean): Long =
            if (zigzag && field in ZIGZAG_FIELDS) zigzag(value) else value

        private fun zigzag(value: Long): Long = (value shl 1) xor (value shr 63)

        private fun varint(out: ByteArrayOutputStream, value: Long) {
            var rest = value
            while (true) {
                if (rest and 0x7f.inv() == 0L) {
                    out.write(rest.toInt())
                    return
                }
                out.write(((rest and 0x7f) or 0x80).toInt())
                rest = rest ushr 7
            }
        }
    }
}
