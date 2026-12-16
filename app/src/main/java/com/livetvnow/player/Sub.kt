package com.livetvnow.player

import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Subscription for profiles activated with a server code. When the main screen opens, the app asks your server
 * (once per start) whether the code is still on and when the subscription ends:
 *  - turned off / moved to another box / deleted: that profile is signed out and the activation screen says why;
 *  - otherwise the end date is kept for Settings and the Renew page, and a reminder shows (at most once a day)
 *    in the last 7 days and after it has ended.
 * No internet or no answer: nothing changes.
 */
object Sub {
    class Info(val expiry: String, val service: String, val renew: String)

    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)
    @Volatile private var checkedFor = ""

    /**
     * What the server last said for the profile in use (activation-code profiles), or, failing that, what the
     * portal itself says this account's end date is (direct portal + MAC logins). Null when neither is known.
     */
    fun info(c: Context): Info? {
        val p = Profiles.current(c) ?: return null
        if (p.act && p.actId.isNotEmpty()) {
            val raw = sp(c).getString("sub|" + p.id, null)
            if (raw != null) {
                val parts = raw.split("|")
                if (parts.size >= 3) return Info(parts[0], parts[1], parts[2])
            }
            return null
        }
        // Not set up with an activation code: fall back to the portal's own account info, if it sent one.
        val portalEnd = Store.api?.portalExpiry ?: ""
        return if (portalEnd.isNotEmpty()) Info(portalEnd, "", "") else null
    }

    /** "Jan 15, 2027" from "2027-01-15" ("" if it can't be read). */
    fun nice(expiry: String): String = try {
        SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(expiry)!!)
    } catch (e: Exception) { "" }

    /** Days from today to the end date (negative = already ended); null if unknown. */
    fun daysLeft(expiry: String): Int? = try {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val end = f.parse(expiry)!!.time
        val today = f.parse(f.format(java.util.Date()))!!.time
        ((end - today) / 86_400_000L).toInt()
    } catch (e: Exception) { null }

    /** One line for Settings: "Active Until Jan 15, 2027" / "Ended Jan 5, 2027". */
    fun line(c: Context): String? {
        val i = info(c) ?: return null
        if (i.expiry.isEmpty()) return "Renew"
        val d = daysLeft(i.expiry) ?: return "Renew"
        return if (d < 0) "Ended " + nice(i.expiry) else "Active Until " + nice(i.expiry)
    }

    /** The renew link for the QR code: your website with this device and service picked. */
    fun renewUrl(c: Context): String {
        val i = info(c)
        if (i == null || i.renew.isEmpty()) return "https://livetvnow.ca/#pricing"
        return "https://livetvnow.ca/?renew=" + java.net.URLEncoder.encode(i.renew, "UTF-8") +
            (if (i.service.isNotEmpty()) "&service=" + java.net.URLEncoder.encode(i.service, "UTF-8") else "")
    }

    /** Call when the main screen opens. */
    fun check(act: AppCompatActivity) {
        val p = Profiles.current(act) ?: return
        if (!p.act || p.actId.isEmpty() || checkedFor == p.id) return
        checkedFor = p.id
        val app = act.applicationContext
        act.lifecycleScope.launch {
            val st = withContext(Dispatchers.IO) { Activation.status(app, p.actId) }
            if (act.isFinishing || act.isDestroyed) return@launch
            // Only act on the profile we asked about (it may have been switched meanwhile).
            if (Profiles.current(act)?.id != p.id) return@launch
            when (st) {
                is Activation.Status.Stop -> signOut(act, p,
                    if (st.why == "off") "This code has been turned off. Contact your provider."
                    else "This code is now used on another box, so this box was signed out. Contact your provider if that's a mistake.")
                is Activation.Status.On -> {
                    sp(act).edit().putString("sub|" + p.id, st.expiry + "|" + st.service + "|" + st.renew).apply()
                    remind(act, st.expiry)
                }
                else -> {}
            }
        }
    }

    /** In the last 7 days and after it has ended: a reminder with Renew, at most once a day. */
    private fun remind(act: AppCompatActivity, expiry: String) {
        if (expiry.isEmpty()) return
        val d = daysLeft(expiry) ?: return
        if (d > 7) return
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
        if (sp(act).getString("sub_reminded", "") == today) return
        sp(act).edit().putString("sub_reminded", today).apply()
        val msg = when {
            d < 0 -> "Your subscription ended on " + nice(expiry) + "."
            d == 0 -> "Your subscription ends today."
            d == 1 -> "Your subscription ends tomorrow."
            else -> "Your subscription ends on " + nice(expiry) + " (in $d days)."
        }
        TvDialog(act).setTitle("Subscription")
            .setMessage(msg + "\n\nRenew now to keep watching.")
            .setPositiveButton("Renew") { _, _ -> act.startActivity(Intent(act, RenewActivity::class.java)) }
            .setNegativeButton("Later", null)
            .show()
    }

    /** Signs this activated profile out (removes it from this box) and shows the activation screen with [why]. */
    fun signOut(act: AppCompatActivity, p: Profiles.P, why: String) {
        Profiles.remove(act, p)
        sp(act).edit().remove("sub|" + p.id).apply()
        Prefs.clearAll(act)
        try { java.io.File(act.filesDir, "channels.json").delete() } catch (e: Exception) { }
        Store.api = null
        Store.channels = emptyList()
        Store.genres = emptyList()
        Store.epg.clear()
        Store.past.clear()
        Store.pastLoaded.clear()
        checkedFor = ""
        act.startActivity(
            Intent(act, LoginActivity::class.java).putExtra("msg", why)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }
}
