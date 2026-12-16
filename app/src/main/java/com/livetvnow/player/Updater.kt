package com.livetvnow.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * In-app updates (the app isn't in a store, so it updates itself).
 *
 * The app reads a small file at the update address, for example https://livetvnow.ca/app/update.json:
 *   {"versionCode": 86, "versionName": "1.86", "apk": "https://livetvnow.ca/app/LiveTVNow.apk", "notes": "Faster movies"}
 * If versionCode is higher than the installed one, it offers the update, downloads the APK and opens Android's
 * installer (Android always asks the customer to press Install).
 */
object Updater {
    /** The livetvnow-updates repo on GitHub: update.json and LiveTVNow.apk in its main folder. */
    const val DEFAULT_URL = "https://raw.githubusercontent.com/tvcitystream/livetvnow-updates/main/update.json"
    /** Also checked (the repo used before): whichever has the newer version wins. */
    private const val SECOND_URL = "https://raw.githubusercontent.com/tvcitystream/livetvnow-app/main/update.json"
    /** The address used up to 2.1.9: treated as "default" so devices move to GitHub. */
    private const val OLD_URL = "https://livetvnow.ca/app/update.json"
    private var checkedThisRun = false

    private fun sp(c: Context) = c.getSharedPreferences("updater", Context.MODE_PRIVATE)
    fun url(c: Context): String {
        val u = sp(c).getString("url", DEFAULT_URL)?.trim().orEmpty()
        return if (u.isEmpty() || u == OLD_URL) DEFAULT_URL else u
    }
    fun setUrl(c: Context, u: String) { sp(c).edit().putString("url", u.trim()).apply() }

    fun installedCode(c: Context): Long = try {
        PackageInfoCompat.getLongVersionCode(c.packageManager.getPackageInfo(c.packageName, 0))
    } catch (e: Exception) { 0L }

    fun installedName(c: Context): String = try {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    class Info(val code: Long, val name: String, val apk: String, val notes: String)

    private fun fetch(c: Context): Info? {
        val main = url(c)
        val list = if (main == DEFAULT_URL) listOf(DEFAULT_URL, SECOND_URL) else listOf(main)
        return list.mapNotNull { try { fetchFrom(it) } catch (e: Exception) { null } }.maxByOrNull { it.code }
    }

    private fun fetchFrom(u: String): Info? {
        val req = okhttp3.Request.Builder().url(u).header("Cache-Control", "no-cache").build()
        Net.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val o = JSONObject(r.body?.string() ?: return null)
            var apk = o.optString("apk")
            // The build writes the website address into update.json. When the update file is read from GitHub,
            // the APK is the one sitting next to it (same folder), so both always come from the same place.
            if (!u.startsWith("https://livetvnow.ca/") && (apk.isBlank() || apk.startsWith("https://livetvnow.ca/")))
                apk = u.substringBeforeLast("/") + "/LiveTVNow.apk"
            if (!apk.startsWith("http")) return null
            return Info(o.optLong("versionCode"), o.optString("versionName"), apk, o.optString("notes"))
        }
    }

    /** Quiet check once per app start: only says something when there is a newer version. */
    fun checkOnStart(act: AppCompatActivity) {
        if (checkedThisRun) return
        checkedThisRun = true
        act.lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) { try { fetch(act) } catch (e: Exception) { null } }
            if (info != null && info.code > installedCode(act) && !act.isFinishing) offer(act, info)
        }
    }

    /** Settings > Check for updates. */
    fun checkNow(act: AppCompatActivity) {
        Toast.makeText(act, "Checking for updates...", Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) { try { fetch(act) } catch (e: Exception) { null } }
            when {
                info == null -> TvDialog(act).setTitle("Update Check Failed")
                    .setMessage("The update address didn't answer:\n" + url(act))
                    .setPositiveButton("OK", null).show()
                info.code > installedCode(act) -> offer(act, info)
                else -> TvDialog(act).setTitle("Up to Date")
                    .setMessage("Version " + installedName(act) + " is the newest.")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    fun changeUrl(act: AppCompatActivity) {
        val e = EditText(act)
        e.setText(url(act))
        e.setSingleLine()
        TvDialog(act).setTitle("Update Address").setView(e)
            .setPositiveButton("Save") { _, _ -> setUrl(act, e.text.toString()) }
            .setNeutralButton("Default") { _, _ -> setUrl(act, DEFAULT_URL) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun offer(act: AppCompatActivity, info: Info) {
        TvDialog(act)
            .setTitle("Update Available: Version " + info.name)
            .setMessage((if (info.notes.isNotBlank()) info.notes + "\n\n" else "") + "You have version " + installedName(act) + ".")
            .setPositiveButton("Update Now") { _, _ -> download(act, info) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun download(act: AppCompatActivity, info: Info) {
        val dlg = TvDialog(act).setTitle("Downloading Update").setMessage("0%").setCancelable(false).show()
        act.lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    // Android 7+ shares the file through a FileProvider; older Android needs a readable file.
                    val dir = if (Build.VERSION.SDK_INT >= 24) File(act.cacheDir, "updates") else (act.getExternalFilesDir(null) ?: act.cacheDir)
                    dir.mkdirs()
                    val out = File(dir, "LiveTVNow-update.apk")
                    out.delete()
                    val req = okhttp3.Request.Builder().url(info.apk).build()
                    Net.client.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
                        .newCall(req).execute().use { r ->
                            if (!r.isSuccessful) return@withContext null
                            val body = r.body ?: return@withContext null
                            val total = body.contentLength()
                            var done = 0L
                            var lastPct = -1
                            body.byteStream().use { inp ->
                                out.outputStream().use { o ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        val n = inp.read(buf)
                                        if (n <= 0) break
                                        o.write(buf, 0, n)
                                        done += n
                                        if (total > 0) {
                                            val pct = (done * 100 / total).toInt()
                                            if (pct != lastPct) { lastPct = pct; withContext(Dispatchers.Main) { dlg.setMessage("$pct%") } }
                                        }
                                    }
                                }
                            }
                        }
                    if (out.length() < 100_000) null else out
                } catch (e: Exception) { null }
            }
            try { dlg.dismiss() } catch (e: Exception) { }
            if (file == null) {
                TvDialog(act).setTitle("Download Failed")
                    .setMessage("Couldn't download the update. Check the internet connection and try again.")
                    .setPositiveButton("OK", null).show()
            } else install(act, file)
        }
    }

    private fun install(act: AppCompatActivity, file: File) {
        // Android 8+: the customer has to allow this app to install apps (asked once).
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            TvDialog(act).setTitle("Allow Updates")
                .setMessage("To install updates, allow LiveTVNow to install apps on the next screen, then come back and press Install.")
                .setPositiveButton("Open Settings") { _, _ ->
                    try {
                        act.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName)))
                    } catch (e: Exception) {
                        Toast.makeText(act, "Open Settings > Apps > LiveTVNow and allow 'Install unknown apps'", Toast.LENGTH_LONG).show()
                    }
                    askInstall(act, file)
                }
                .setNegativeButton("Cancel", null).show()
            return
        }
        launchInstaller(act, file)
    }

    /** Shown under the settings screen, so it's waiting when the customer comes back. */
    private fun askInstall(act: AppCompatActivity, file: File) {
        TvDialog(act).setTitle("Install Update")
            .setMessage("When you've allowed LiveTVNow to install apps, press Install.")
            .setPositiveButton("Install") { _, _ -> install(act, file) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun launchInstaller(act: AppCompatActivity, file: File) {
        try {
            val uri = if (Build.VERSION.SDK_INT >= 24) FileProvider.getUriForFile(act, act.packageName + ".updates", file)
                else { file.setReadable(true, false); Uri.fromFile(file) }
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            act.startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(act, "Couldn't open the installer: " + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }
}
