package com.livetvnow.player

import android.content.Context
import android.os.Build
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Locks the saved connection details (portal, MAC, serial, device ID and the profile list) with a key kept in the
 * box's own security store (Android Keystore). The key can't be copied off the box, so even on a rooted box the saved
 * settings only show scrambled text. Where a box has no working security store (very old or broken ones), the details
 * are kept as before, so the app always works.
 * Stored form: "v1:" + base64(12-byte IV + AES-GCM ciphertext).
 */
object Vault {
    private const val ALIAS = "ltn_vault"
    private const val PFX = "v1:"
    private val opened = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var keyCache: SecretKey? = null
    @Volatile private var broken = false

    private fun key(): SecretKey? {
        if (broken || Build.VERSION.SDK_INT < 23) return null
        keyCache?.let { return it }
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            var k = (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            if (k == null && Build.VERSION.SDK_INT >= 23) k = makeKey()
            if (k == null) { broken = true; return null }
            // Self-test once: if this box's security store doesn't work properly, don't use it at all.
            val t = encrypt(k, "ok")
            if (decrypt(k, t) != "ok") { broken = true; return null }
            keyCache = k
            k
        } catch (e: Exception) {
            broken = true
            null
        }
    }

    @androidx.annotation.RequiresApi(23)
    private fun makeKey(): SecretKey {
        val g = KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return g.generateKey()
    }

    private fun encrypt(k: SecretKey, plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, k)
        val body = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PFX + Base64.encodeToString(body, Base64.NO_WRAP)
    }

    private fun decrypt(k: SecretKey, stored: String): String {
        val body = Base64.decode(stored.substring(PFX.length), Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, body, 0, 12))
        return String(c.doFinal(body, 12, body.size - 12), Charsets.UTF_8)
    }

    /** For saving: the locked form (or the plain text where the box can't lock). Empty stays empty. */
    fun seal(plain: String): String {
        if (plain.isEmpty()) return plain
        val k = key() ?: return plain
        return try { encrypt(k, plain).also { opened[it] = plain } } catch (e: Exception) { plain }
    }

    /** For reading: the plain text. Older plain values are returned as they are. "" if it can't be opened. */
    fun open(stored: String?): String {
        if (stored == null || stored.isEmpty()) return ""
        if (!stored.startsWith(PFX)) return stored
        opened[stored]?.let { return it }
        val k = key() ?: return ""
        return try { decrypt(k, stored).also { opened[stored] = it } } catch (e: Exception) { "" }
    }

    /** Short one-way tag used in setting names instead of the portal address or MAC (so they don't show there either). */
    fun tag(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(("ltn-k:" + s).toByteArray(Charsets.UTF_8))
        return "h" + d.copyOf(10).joinToString("") { String.format("%02x", it.toInt() and 0xff) }
    }

    /**
     * Once, at app start: locks details saved by older versions, and renames old settings whose names held the
     * portal address or MAC (so nothing learned is lost, like the working portal path or the adult groups).
     */
    fun upgrade(c: Context) {
        val sp = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)
        if (sp.getBoolean("vault_v1", false)) return
        val e = sp.edit()
        for (k in listOf("portal", "mac", "serial", "devid", "profiles")) {
            val v = sp.getString(k, null) ?: continue
            if (v.isNotEmpty() && !v.startsWith(PFX)) e.putString(k, seal(v))
        }
        // "load|<portal>|<mac>", "cens|<portal>|<mac>", "censok|...", "ppin|...", "catch|...", "vodmode|..."
        val prefixes = listOf("load|", "cens|", "censok|", "ppin|", "catch|", "vodmode|")
        for ((k, v) in sp.all) {
            val p = prefixes.firstOrNull { k.startsWith(it) } ?: continue
            val rest = k.substring(p.length)
            val cut = rest.lastIndexOf('|')
            if (cut <= 0) continue
            val portal = rest.substring(0, cut)
            val mac = rest.substring(cut + 1)
            if (portal.startsWith("h") && portal.length == 21 && !portal.contains(".")) continue // already a tag
            val nk = p + tag(portal) + "|" + tag(mac)
            when (v) {
                is String -> e.putString(nk, if (p == "load|") seal(v) else v)
                is Boolean -> e.putBoolean(nk, v)
                is Int -> e.putInt(nk, v)
                is Long -> e.putLong(nk, v)
                else -> continue
            }
            e.remove(k)
        }
        e.remove("epgstale_for")
        e.putBoolean("vault_v1", true)
        e.apply()
    }
}
