package com.ljyh.mei.data.network

import kotlin.math.abs
import kotlin.math.sin

/** Payload cipher of the device fingerprint upload: keyed digest, white-box block cipher, CBC with PKCS#7 padding. */
internal object NeteaseDeviceCipher {
    private const val M32 = 0xffffffffL
    private val T = LongArray(64) { (abs(sin(it + 1.0)) * 4294967296.0).toLong() }
    private val ORDER = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 8, 9, 7, 11, 10, 12, 13, 14, 15,
        1, 6, 11, 0, 5, 10, 15, 4, 9, 14, 3, 8, 13, 2, 7, 12,
        5, 8, 11, 14, 1, 4, 7, 10, 13, 0, 3, 6, 9, 12, 15, 2,
        0, 7, 14, 5, 12, 3, 10, 1, 8, 15, 6, 13, 4, 11, 2, 9,
    )
    private val SHIFTS = intArrayOf(7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21)
    private val MASK = 0x83cfc387L
    private val TABLES = arrayOf(FP_T0, FP_T1, FP_T2, FP_T3, FP_T4, FP_T5, FP_T6, FP_T7)

    fun encrypt(key: ByteArray, plaintext: ByteArray): ByteArray {
        var previous = chainingVector(key)
        val padding = 16 - (plaintext.size and 15)
        val data = plaintext + ByteArray(padding) { padding.toByte() }
        val out = ByteArray(data.size)
        for (offset in data.indices step 16) {
            val block = ByteArray(16) { (data[offset + it].toInt() xor previous[it].toInt()).toByte() }
            previous = encryptBlock(block)
            previous.copyInto(out, offset)
        }
        return out
    }

    private fun chainingVector(key: ByteArray): ByteArray =
        digest(FP_IV2, digest(FP_IV1, key))

    private fun digest(iv: ByteArray, message: ByteArray): ByteArray {
        val buffer = ByteArray(64)
        message.copyInto(buffer)
        buffer[16] = 0x80.toByte()
        buffer[56] = 0x80.toByte()
        buffer[57] = 0x02
        val m = LongArray(16) { le32(buffer, it * 4) }
        val h = LongArray(4) { le32(iv, it * 4) }
        var a = h[0] xor MASK
        var b = h[1] xor MASK
        var c = h[2] xor MASK
        var d = h[3] xor MASK
        var x = (a + T[0] + m[ORDER[0]]) and M32
        for (i in 0 until 64) {
            val f = when (i / 16) {
                0 -> (b and c) or (b.inv() and d)
                1 -> (b and d) or (c and d.inv())
                2 -> b xor c xor d
                else -> c xor (b or d.inv())
            }
            val v = (rotl((x + f) and M32, SHIFTS[i]) + b) and M32
            val na = d
            d = c
            c = b
            b = v
            a = na
            x = if (i < 63) (a + T[i + 1] + m[ORDER[i + 1]]) and M32 else 0
        }
        val out = ByteArray(16)
        longToLe((h[0] xor MASK) + a, out, 0)
        longToLe((h[1] xor MASK) + b, out, 4)
        longToLe((h[2] xor MASK) + c, out, 8)
        longToLe((h[3] xor MASK) + d, out, 12)
        return out
    }

    private fun encryptBlock(block: ByteArray): ByteArray {
        val s = LongArray(4) { be32(block, it * 4) xor intToLong(FP_RK[it]) }
        round(s, TABLES[0], 4, first = true)
        for (r in 0 until 8) round(s, TABLES[FP_TIDX[r].toInt() and 0xff], 8 + 4 * r, first = false)
        val out = ByteArray(16)
        for (j in 0 until 4) {
            var value = 0L
            value = value or (intToLong(FP_SB[(s[j] ushr 24).toInt()]) and 0xff000000L)
            value = value or (intToLong(FP_SB[(s[(j + 1) and 3] ushr 16).toInt() and 0xff]) and 0xff0000L)
            value = value or (intToLong(FP_SB[(s[(j + 2) and 3] ushr 8).toInt() and 0xff]) and 0xff00L)
            value = value or (intToLong(FP_SB[(s[(j + 3) and 3]).toInt() and 0xff]) and 0xffL)
            value = value xor intToLong(FP_RK[40 + j])
            longToBe(value, out, j * 4)
        }
        return out
    }

    private fun round(s: LongArray, table: IntArray, rk: Int, first: Boolean) {
        val t = { index: Int -> intToLong(table[index]) }
        val byte = { v: Long, j: Int -> ((v ushr (8 * (3 - j))) and 0xff).toInt() }
        val col = LongArray(4)
        if (first) {
            for (j in 0 until 4) {
                col[j] = t(byte(s[j], 0)) xor ror(t(byte(s[(j + 1) and 3], 1)), 8) xor
                    ror(t(byte(s[(j + 2) and 3], 2)), 16) xor ror(t(byte(s[(j + 3) and 3], 3)), 24) xor intToLong(FP_RK[rk + j])
            }
            for (j in 0 until 4) s[j] = col[j]
            return
        }
        col[0] = t(byte(s[0], 0)) xor ror(t(byte(s[1], 1)), 8) xor ror(t(byte(s[2], 2)), 16) xor intToLong(FP_RK[rk]) xor ror(t(byte(s[3], 3)), 24)
        col[1] = t(byte(s[3], 0)) xor ror(t(byte(s[0], 1)), 8) xor ror(t(byte(s[1], 2)), 16) xor intToLong(FP_RK[rk + 3]) xor ror(t(byte(s[2], 3)), 24)
        col[2] = t(byte(s[1], 0)) xor ror(t(byte(s[2], 1)), 8) xor ror(t(byte(s[3], 2)), 16) xor intToLong(FP_RK[rk + 1]) xor ror(t(byte(s[0], 3)), 24)
        col[3] = t(byte(s[2], 0)) xor ror(t(byte(s[3], 1)), 8) xor ror(t(byte(s[0], 2)), 16) xor intToLong(FP_RK[rk + 2]) xor ror(t(byte(s[1], 3)), 24)
        s[0] = col[0]
        s[1] = col[2]
        s[2] = col[3]
        s[3] = col[1]
    }

    private fun rotl(x: Long, s: Int): Long = ((x shl s) or (x ushr (32 - s))) and M32

    private fun ror(x: Long, s: Int): Long = ((x ushr s) or (x shl (32 - s))) and M32

    private fun intToLong(v: Int): Long = (v.toLong()) and M32

    private fun le32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xff) or ((b[off + 1].toLong() and 0xff) shl 8) or ((b[off + 2].toLong() and 0xff) shl 16) or ((b[off + 3].toLong() and 0xff) shl 24)

    private fun be32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xff) shl 24) or ((b[off + 1].toLong() and 0xff) shl 16) or ((b[off + 2].toLong() and 0xff) shl 8) or (b[off + 3].toLong() and 0xff)

    private fun longToLe(v: Long, b: ByteArray, off: Int) {
        b[off] = v.toByte()
        b[off + 1] = (v ushr 8).toByte()
        b[off + 2] = (v ushr 16).toByte()
        b[off + 3] = (v ushr 24).toByte()
    }

    private fun longToBe(v: Long, b: ByteArray, off: Int) {
        b[off] = (v ushr 24).toByte()
        b[off + 1] = (v ushr 16).toByte()
        b[off + 2] = (v ushr 8).toByte()
        b[off + 3] = v.toByte()
    }
}
