package com.livetvnow.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sync button (Settings > Profiles, activated profiles only): backs up favorites, last category/channel,
 * VOD history/favorites and custom groups to the server, tied to the activation code so the same code
 * brings them back on any box that redeems it (a reinstall, or a brand new device). Manual, not automatic:
 * nothing is pushed or pulled unless the button is pressed, or a code is freshly redeemed.
 */
object Sync {
    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)

    /** Epoch millis of the last successful push for this profile; 0 if it's never been synced. */
    fun lastSynced(c: Context, p: Profiles.P): Long = sp(c).getLong("synced_" + p.id, 0L)
    private fun setLastSynced(c: Context, p: Profiles.P, t: Long) { sp(c).edit().putLong("synced_" + p.id, t).apply() }

    private const val STALE_DAYS = 14

    /** What the Sync menu item shows next to it. */
    fun statusText(c: Context, p: Profiles.P): String {
        val t = lastSynced(c, p)
        if (t == 0L) return "Never Synced"
        val days = (System.currentTimeMillis() - t) / 86400000L
        val d = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(t))
        return "Last Synced: $d" + (if (days >= STALE_DAYS) " — Sync Recommended" else "")
    }

    /** Everything a profile would lose on an uninstall, keyed the same way Prefs/VodLib/Cust already key it. */
    private fun buildBlob(c: Context, p: Profiles.P): String {
        val raw = sp(c)
        val o = JSONObject()
        o.put("v", 1)
        o.put("favs", JSONArray(raw.getStringSet("favs_" + p.id, emptySet())?.toList() ?: emptyList<String>()))
        o.put("lastcat", raw.getString("lastcat_" + p.id, "all"))
        o.put("fullch", raw.getString("fullch_" + p.id, ""))
        o.put("vhist", raw.getString("vhist|pid:" + p.id, "[]"))
        o.put("vfav", raw.getString("vfav|pid:" + p.id, "[]"))
        o.put("cust_l", raw.getString("cust_l_" + p.id, "{}"))
        o.put("cust_v", raw.getString("cust_v_" + p.id, "{}"))
        return o.toString()
    }

    /** Applies a pulled-down blob to this profile's own keys. Anything missing or malformed is just skipped. */
    private fun applyBlob(c: Context, p: Profiles.P, blob: String) {
        val o = try { JSONObject(blob) } catch (e: Exception) { return }
        val e = sp(c).edit()
        o.optJSONArray("favs")?.let { a ->
            val s = HashSet<String>()
            for (i in 0 until a.length()) s.add(a.optString(i))
            e.putStringSet("favs_" + p.id, s)
        }
        if (o.has("lastcat")) e.putString("lastcat_" + p.id, o.optString("lastcat", "all"))
        if (o.has("fullch")) e.putString("fullch_" + p.id, o.optString("fullch", ""))
        if (o.has("vhist")) e.putString("vhist|pid:" + p.id, o.optString("vhist", "[]"))
        if (o.has("vfav")) e.putString("vfav|pid:" + p.id, o.optString("vfav", "[]"))
        if (o.has("cust_l")) e.putString("cust_l_" + p.id, o.optString("cust_l", "{}"))
        if (o.has("cust_v")) e.putString("cust_v_" + p.id, o.optString("cust_v", "{}"))
        e.apply()
    }

    /** Pushes this profile's data up. Call off the main thread (it's a network call). True on success. */
    fun push(c: Context, p: Profiles.P): Boolean {
        if (!p.act || p.actId.isEmpty()) return false
        val ok = Activation.pushData(c, p.actId, buildBlob(c, p))
        if (ok) setLastSynced(c, p, System.currentTimeMillis())
        return ok
    }

    /** Pulls down whatever was last synced for this code and applies it. Silent no-op if there's nothing
     * yet, or the network isn't reachable - never throws, never shows anything. Call off the main thread. */
    fun pullAndApply(c: Context, p: Profiles.P) {
        if (!p.act || p.actId.isEmpty()) return
        val blob = Activation.pullData(c, p.actId) ?: return
        applyBlob(c, p, blob)
    }
}
