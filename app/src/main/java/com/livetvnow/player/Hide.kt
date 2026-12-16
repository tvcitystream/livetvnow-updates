package com.livetvnow.player

import android.util.Base64

/** Keeps a few fixed strings (server addresses, the signing check) from showing up as plain text inside the app file. */
object Hide {
    private val K = byteArrayOf(75, 43, 93, 59, 113, 6, 25, 18, 102, 127, 126, 20, 19, 54, 89, 35, 66, 77, 50, 32, 46, 94, 101)

    fun d(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val o = ByteArray(b.size) { i -> (b[i].toInt() xor K[i % K.size].toInt()).toByte() }
        return String(o, Charsets.UTF_8)
    }
}
