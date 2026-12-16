package com.livetvnow.player

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Copy protection: the app checks it is signed with your release key (SHA-256 42:65:BD:49:DF:2E:...:20:05:B6:25,
 * read from the published LiveTVNow.apk). A modified or rebranded copy is signed with another key and won't open.
 * If Android can't tell us the signature at all, the app opens anyway (never lock out a real customer by mistake).
 */
object Genuine {
    private val RELEASE_SHA256: String = Hide.d("fxlrDjNCLSsiOUxRVQVsGnJ7dBgbaCN4HW0OMj5cU1NIPCcqBmwTeg4DFh8fXH4ZGw1CPlxXUjlMJCMDGxVweA==")

    /**
     * True when a debugger or a hooking tool (Frida) is plainly attached to this release app. Fails open: any doubt,
     * error or a debug build means "no", so a real customer is never locked out (rooted boxes are not blocked).
     */
    fun tampered(ctx: Context): Boolean {
        return try {
            if ((ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return false
            if (android.os.Debug.isDebuggerConnected()) return true
            val maps = java.io.File("/proc/self/maps")
            if (!maps.canRead()) return false
            maps.bufferedReader().useLines { ls -> ls.any { l -> l.contains("frida", true) || l.contains("gum-js", true) } }
        } catch (e: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    fun ok(ctx: Context): Boolean {
        return try {
            val pm = ctx.packageManager
            val certs: List<ByteArray> = if (Build.VERSION.SDK_INT >= 28) {
                val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val si = info.signingInfo ?: return true
                val arr = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
                (arr ?: return true).map { it.toByteArray() }
            } else {
                val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
                (info.signatures ?: return true).map { it.toByteArray() }
            }
            if (certs.isEmpty()) return true
            certs.any { cert ->
                MessageDigest.getInstance("SHA-256").digest(cert).joinToString("") { String.format("%02X", it.toInt() and 0xff) } == RELEASE_SHA256
            }
        } catch (e: Exception) {
            true
        }
    }
}
