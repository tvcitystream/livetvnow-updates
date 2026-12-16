package com.livetvnow.player

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 8-character activation codes. The code itself is never stored anywhere: from it, the app works out (slowly, on
 * purpose) a code ID and a key. Your server (Supabase, table app_activations) keeps only the code ID and the
 * customer's locked details (portal, MAC, serial, name); only the right code opens them. The server also limits how
 * many boxes may use a code, can turn a code off, and slows down anyone guessing codes.
 * Codes made before the server existed are still found in activations.txt (public livetvnow-updates repo).
 * Locked details: base64 of 12-byte IV + AES-GCM ciphertext of {"p":portal,"m":mac,"s":serial,"n":name}.
 */
object Activation {
    val URL_MAIN: String = Hide.d("I18pSwI8Nj0UHgk6dF8tSzcvR1NLLAYkRSleH3I3cQkSUWBlVTBXOz5GUks/CGRHNE0Ucm98CQhTYWNSOFcnPh1NTzcLZEo+TxhweGYPEBBnPUIhVw==")
    /** Your website's Supabase (the same public address and publishable key your website uses). */
    private val SB_URL: String = Hide.d("I18pSwI8Nj0EERltYFQ4UjAkX1VCPBMtQDtUAihqZxYeHHVgU3dALQ==")
    private val SB_KEY: String = Hide.d("OEkCSwRkdXsVFx92f1MGYiMdZU5bFTc4TB90K21hcDAsDHZCQQZxc3RecFgaVg==")
    /** No 0/O, 1/I/L, so a code read off a screen or a text message can't be mistyped that way. */
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    private const val ROUNDS = 60000
    private val SALT = "LiveTVNow-activation-v1".toByteArray()

    /** [id] = the code's ID (kept with the profile for the subscription check; "" for codes from the old file). */
    class Details(val portal: String, val mac: String, val serial: String, val name: String, val id: String = "")

    /** "k7m4-q9tx" -> "K7M4Q9TX"; null when it isn't 8 code characters (codes never use 0, 1, O, I or L). */
    fun clean(code: String): String? {
        val c = code.uppercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }
        return if (c.length == 8 && c.all { it in ALPHABET }) c else null
    }

    fun pretty(code: String): String = code.substring(0, 4) + "-" + code.substring(4)

    fun newCode(): String {
        val r = SecureRandom()
        return (1..8).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("")
    }

    /** PBKDF2-HMAC-SHA256 written out (same result on every Android version). */
    private fun pbkdf2(pass: ByteArray, salt: ByteArray, rounds: Int, len: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(pass, "HmacSHA256"))
        val out = ByteArray(len)
        var block = 1
        var pos = 0
        while (pos < len) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (i in 1 until rounds) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            val n = minOf(t.size, len - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            block++
        }
        return out
    }

    /** Line ID (16 hex) and AES key for a code. Takes about a second on a TV stick. */
    private fun derive(code: String): Pair<String, ByteArray> {
        val d = pbkdf2(code.toByteArray(), SALT, ROUNDS, 40)
        val id = d.copyOfRange(0, 8).joinToString("") { String.format("%02x", it.toInt() and 0xff) }
        return id to d.copyOfRange(8, 40)
    }

    class NotFound : Exception()
    /** The server said no: "limit" (used on too many boxes), "off" (turned off), "busy" (too many tries, wait a minute). */
    class Refused(val why: String) : Exception(why)

    /** This box's ID for the server: a one-way tag of Android's ID for this app (stays the same after a reinstall). */
    fun boxId(ctx: Context): String {
        var a = try {
            android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: ""
        } catch (e: Exception) { "" }
        if (a.isEmpty() || a == "9774d56d682e549c") {
            // No usable Android ID on this box: make one and keep it.
            val sp = ctx.getSharedPreferences("ltn", Context.MODE_PRIVATE)
            a = sp.getString("box_rand", "") ?: ""
            if (a.isEmpty()) { a = java.util.UUID.randomUUID().toString(); sp.edit().putString("box_rand", a).apply() }
        }
        val d = java.security.MessageDigest.getInstance("SHA-256").digest(("ltn-box:" + ctx.packageName + ":" + a).toByteArray())
        return d.copyOf(16).joinToString("") { String.format("%02x", it.toInt() and 0xff) }
    }

    /** Calls one of the server functions (app_redeem / app_status) and returns its answer. Throws on network errors. */
    private fun rpc(fn: String, body: JSONObject): JSONObject {
        val c = URL("$SB_URL/rest/v1/rpc/$fn").openConnection() as HttpURLConnection
        c.connectTimeout = 12000
        c.readTimeout = 15000
        c.requestMethod = "POST"
        c.doOutput = true
        c.useCaches = false
        c.setRequestProperty("apikey", SB_KEY)
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json")
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    /** Opens locked details with the code's key. */
    private fun unlock(blob: String, key: ByteArray, id: String): Details {
        val body = Base64.decode(blob, Base64.DEFAULT)
        if (body.size < 13) throw NotFound()
        val cp = Cipher.getInstance("AES/GCM/NoPadding")
        cp.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, body, 0, 12))
        val o = JSONObject(String(cp.doFinal(body, 12, body.size - 12)))
        return Details(o.optString("p"), o.optString("m"), o.optString("s"), o.optString("n"), id)
    }

    /**
     * Activate: asks your server first (it checks the box limit and whether the code is on), then the old
     * activations.txt for codes made before the server. Throws NotFound, Refused, or a network error.
     */
    fun lookup(ctx: Context, code: String): Details {
        val (id, key) = derive(code)
        var serverReached = false
        try {
            val r = rpc("app_redeem", JSONObject().put("p_id", id).put("p_box", boxId(ctx)))
            serverReached = true
            if (r.optBoolean("ok", false)) return unlock(r.optString("blob"), key, id)
            when (val why = r.optString("error")) {
                "limit", "off", "busy" -> throw Refused(why)
                // "not_found": maybe an older code from activations.txt
            }
        } catch (e: Refused) {
            throw e
        } catch (e: Exception) {
            // Server not reachable (or not set up yet): try the file below.
        }
        return try {
            lookupFile(id, key)
        } catch (e: NotFound) {
            throw e
        } catch (e: Exception) {
            if (serverReached) throw NotFound() else throw e
        }
    }

    private fun lookupFile(id: String, key: ByteArray): Details {
        val c = URL(URL_MAIN + "?t=" + System.currentTimeMillis() / 60000).openConnection() as HttpURLConnection
        c.connectTimeout = 12000
        c.readTimeout = 15000
        c.useCaches = false
        val text = try {
            if (c.responseCode == 404) throw NotFound()
            if (c.responseCode != 200) throw java.io.IOException("HTTP " + c.responseCode)
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
        val line = text.lineSequence().map { it.trim() }.firstOrNull { !it.startsWith("#") && it.startsWith("$id:") } ?: throw NotFound()
        return unlock(line.substringAfter(':'), key, "")
    }

    /** What the server says about an activated profile. */
    sealed class Status {
        /** On; [expiry] is "2027-01-15" or "" when there's no subscription on file. [renew] = the device for the renew link. */
        class On(val expiry: String, val state: String, val service: String, val renew: String) : Status()
        /** Turned off on the admin page, or this box was reset off the code (or the code was deleted). */
        class Stop(val why: String) : Status()
        /** No answer (no internet, server down): change nothing. */
        object Unknown : Status()
    }

    /** Asks the server whether this profile's code is still on, and when the subscription ends. */
    fun status(ctx: Context, id: String): Status {
        if (id.isEmpty()) return Status.Unknown
        return try {
            val r = rpc("app_status", JSONObject().put("p_id", id).put("p_box", boxId(ctx)))
            if (r.optBoolean("ok", false)) {
                if (!r.optBoolean("active", true)) Status.Stop("off")
                else Status.On(r.optString("expiry").let { if (it == "null") "" else it }, r.optString("status"),
                    r.optString("service").let { if (it == "null") "" else it }, r.optString("renew").let { if (it == "null") "" else it })
            } else when (r.optString("error")) {
                "not_registered", "not_found" -> Status.Stop(r.optString("error"))
                else -> Status.Unknown
            }
        } catch (e: Exception) {
            Status.Unknown
        }
    }

    /** Sync button (Settings > Profiles): pushes a profile's favorites/history/groups blob, tied to this
     * code's id (never the code itself). Server checks the code is still a real, active one before saving. */
    fun pushData(ctx: Context, id: String, blob: String): Boolean {
        if (id.isEmpty()) return false
        return try {
            rpc("app_save_data", JSONObject().put("p_id", id).put("p_box", boxId(ctx)).put("p_blob", blob)).optBoolean("ok", false)
        } catch (e: Exception) { false }
    }

    /** Whatever was last pushed for this code, or null if there's nothing yet, it's offline, or the code
     * isn't valid. Never throws. */
    fun pullData(ctx: Context, id: String): String? {
        if (id.isEmpty()) return null
        return try {
            val r = rpc("app_load_data", JSONObject().put("p_id", id).put("p_box", boxId(ctx)))
            if (!r.optBoolean("ok", false)) return null
            val b = r.optString("blob")
            if (b.isEmpty() || b == "null") null else b
        } catch (e: Exception) { null }
    }

    fun copy(ctx: Context, label: String, text: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        } catch (e: Exception) { }
    }
}
