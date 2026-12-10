// SPDX-License-Identifier: GPL-3.0-only
// SM3 密码杂凑算法（GB/T 32905-2016）——非凡TV移植版自带实现，
// 替换原版 bouncycastle 依赖（bcprov ~8MB，仅用到 SM3 一个类，自写更轻）
package com.hongguotv.core

internal object Sm3 {
    private val IV = intArrayOf(
        0x7380166f.toInt(), 0x4914b2b9.toInt(), 0x172442d7.toInt(), 0xda8a0600.toInt(),
        0xa96f30bc.toInt(), 0x163138aa.toInt(), 0xe38dee4d.toInt(), 0xb0fb0e4e.toInt())

    private fun rot(x: Int, n: Int): Int = Integer.rotateLeft(x, n)
    private fun p0(x: Int): Int = x xor rot(x, 9) xor rot(x, 17)
    private fun p1(x: Int): Int = x xor rot(x, 15) xor rot(x, 23)
    private fun t(j: Int): Int = if (j < 16) 0x79cc4519 else 0x7a879d8a.toInt()

    private fun cf(v: IntArray, w: IntArray, wp: IntArray): IntArray {
        val out = IntArray(8)
        var a = v[0]; var b = v[1]; var c = v[2]; var d = v[3]
        var e = v[4]; var f = v[5]; var g = v[6]; var h = v[7]
        for (j in 0 until 64) {
            // 非凡TV修复：FF/GG 逐行对齐旧版 Java——字节用的是魔改 SM3（与国标不同，真机验证以旧版为准）
            val ff = if (j < 16) a xor b xor c else (a and b) or (a and c) or (b and c)
            val gg = if (j < 16) e xor f xor g else (e and f) or (e.inv() and g)
            val ss1 = rot(rot(a, 12) + e + rot(t(j), j % 32), 7)
            val ss2 = ss1 xor rot(a, 12)
            val tt1 = ff + d + ss2 + wp[j]
            val tt2 = gg + h + ss1 + w[j]
            d = c; c = rot(b, 9); b = a; a = tt1
            h = g; g = rot(f, 19); f = e; e = p0(tt2)
        }
        out[0] = a xor v[0]; out[1] = b xor v[1]; out[2] = c xor v[2]; out[3] = d xor v[3]
        out[4] = e xor v[4]; out[5] = f xor v[5]; out[6] = g xor v[6]; out[7] = h xor v[7]
        return out
    }

    fun hash(message: ByteArray): ByteArray {
        // 填充：0x80 + 0 至 56 mod 64 + 64bit 大端长度
        val bitLen = message.size.toLong() * 8
        val padded = ByteArray(((message.size + 8) / 64 + 1) * 64)
        message.copyInto(padded)
        padded[message.size] = 0x80.toByte()
        for (i in 0 until 8) padded[padded.size - 8 + i] = (bitLen ushr ((7 - i) * 8)).toByte()
        // 分组压缩
        var v = IV
        val w = IntArray(68); val wp = IntArray(64)
        for (block in padded.indices step 64) {
            for (i in 0 until 16) w[i] = ((padded[block + i * 4].toInt() and 255) shl 24) or
                    ((padded[block + i * 4 + 1].toInt() and 255) shl 16) or
                    ((padded[block + i * 4 + 2].toInt() and 255) shl 8) or
                    (padded[block + i * 4 + 3].toInt() and 255)
            for (i in 16 until 68) w[i] = p1(w[i - 16] xor w[i - 9] xor rot(w[i - 3], 15)) xor
                    rot(w[i - 13], 7) xor w[i - 6]   // 非凡TV修复：逐行对齐旧版 HongguoStreamResolver.sm3（真机验证通过），最后一项是 w[i-6]，之前误写 w[i-16]
            for (i in 0 until 64) wp[i] = w[i] xor w[i + 4]
            v = cf(v, w, wp)
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (v[i] ushr 24).toByte()
            out[i * 4 + 1] = (v[i] ushr 16).toByte()
            out[i * 4 + 2] = (v[i] ushr 8).toByte()
            out[i * 4 + 3] = v[i].toByte()
        }
        return out
    }
}
