package com.livetvnow.player

import android.content.Context

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("ltn", Context.MODE_PRIVATE)
    // Connection details are kept locked (Vault); setting names use one-way tags instead of the portal address / MAC.
    fun portal(c: Context): String = Vault.open(sp(c).getString("portal", ""))
    fun mac(c: Context): String = Vault.open(sp(c).getString("mac", ""))
    private fun who(c: Context) = Vault.tag(portal(c).trim().lowercase()) + "|" + Vault.tag(mac(c))
    private fun who(portal: String, mac: String) = Vault.tag(portal.trim().lowercase()) + "|" + Vault.tag(mac)
    /** The portal's adult (censored) categories for the current profile, kept between app starts. */
    fun censored(c: Context): Set<String> = (sp(c).getString("cens|" + who(c), "") ?: "").split(",").filter { it.isNotEmpty() }.toSet()
    fun setCensored(c: Context, ids: Set<String>) { sp(c).edit().putString("cens|" + who(c), ids.joinToString(",")).putBoolean("censok|" + who(c), true).apply() }
    /** True once the adult categories have been read for this profile (so a profile from an older version gets checked once). */
    fun censoredKnown(c: Context): Boolean = sp(c).getBoolean("censok|" + who(c), false)
    /** The portal's parental password for the current profile (from its profile, e.g. "0000"). */
    fun portalPin(c: Context): String = sp(c).getString("ppin|" + who(c), "") ?: ""
    fun setPortalPin(c: Context, v: String) { sp(c).edit().putString("ppin|" + who(c), v).apply() }
    fun serial(c: Context): String = Vault.open(sp(c).getString("serial", ""))
    fun devId(c: Context): String = Vault.open(sp(c).getString("devid", ""))
    fun save(c: Context, portal: String, mac: String, serial: String, devId: String) {
        sp(c).edit().putString("portal", Vault.seal(portal)).putString("mac", Vault.seal(mac))
            .putString("serial", Vault.seal(serial)).putString("devid", Vault.seal(devId)).apply()
    }
    /** Box model sent to portals (Settings > Profiles > STB Model). */
    fun stbModel(c: Context): String = sp(c).getString("stbmodel", "MAG250") ?: "MAG250"
    fun setStbModel(c: Context, v: String) { sp(c).edit().putString("stbmodel", v).apply() }
    fun aspect(c: Context): Int = sp(c).getInt("aspect2", 0)
    fun setAspect(c: Context, v: Int) { sp(c).edit().putInt("aspect2", v).apply() }
    fun buffer(c: Context): Int = sp(c).getInt("buffer", 1)
    fun setBuffer(c: Context, v: Int) { sp(c).edit().putInt("buffer", v).apply() }
    fun clearAll(c: Context) {
        sp(c).edit().remove("portal").remove("mac").remove("serial").remove("devid").apply()
    }
    fun autonext(c: Context): Boolean = sp(c).getBoolean("autonext", true)
    fun setAutonext(c: Context, v: Boolean) { sp(c).edit().putBoolean("autonext", v).apply() }
    /** Episodes played in a row with no button pressed before asking "Are you still watching?" (0 = never). */
    fun stillAsk(c: Context): Int = sp(c).getInt("stillask", 5)
    fun setStillAsk(c: Context, v: Int) { sp(c).edit().putInt("stillask", v).apply() }
    /** Working portal address per portal + MAC, so logins skip the search. */
    fun loadPath(c: Context, portal: String, mac: String): String = Vault.open(sp(c).getString("load|" + who(portal, mac), ""))
    /**
     * The address that worked for this portal + MAC, or else the one that worked for the same portal with another MAC
     * (a new MAC then signs in with one request instead of trying a dozen addresses, which strict portals block).
     */
    fun loadPathAny(c: Context, portal: String, mac: String): String {
        loadPath(c, portal, mac).let { if (it.isNotEmpty()) return it }
        val prefix = "load|" + Vault.tag(portal.trim().lowercase()) + "|"
        val v = sp(c).all.entries.firstOrNull { it.key.startsWith(prefix) && (it.value as? String)?.isNotEmpty() == true }?.value as? String
        return Vault.open(v)
    }
    fun setLoadPath(c: Context, portal: String, mac: String, v: String) { if (v.isNotEmpty()) sp(c).edit().putString("load|" + who(portal, mac), Vault.seal(v)).apply() }
    /** TV guide size: 0 compact, 1 normal, 2 large. */
    /** Guide size: 0 compact (default), 1 normal, 2 large. */
    /**
     * Guide size: 0 Small (default), 1 Medium (the old Compact), 2 Large (the old Normal). Saved under a new name;
     * someone who had picked the old Normal or Large gets Large.
     */
    fun guideSize(c: Context): Int {
        val s = sp(c)
        if (s.contains("guidesize2")) return s.getInt("guidesize2", 0)
        return if (s.getInt("guidesize", 0) >= 1) 2 else 0
    }
    fun setGuideSize(c: Context, v: Int) { sp(c).edit().putInt("guidesize2", v).apply() }
    /** Main page channel list: 0 = full rows, 1 = compact rows (now & next, shorter) (default), 2 = smallest rows + program list under the preview. */
    fun listStyle(c: Context): Int = sp(c).getInt("liststyle", 1)
    fun setListStyle(c: Context, v: Int) { sp(c).edit().putInt("liststyle", v).apply() }
    /** Main page sides: true (default) = channel list on the left, preview and info on the right; false = the old way round. */
    fun listLeft(c: Context): Boolean = sp(c).getBoolean("listleft", true)
    fun setListLeft(c: Context, v: Boolean) { sp(c).edit().putBoolean("listleft", v).apply() }
    /** Settings > Appearance > Row Borders: a thin outline around each channel row (a card look). Off by default. */
    fun rowBorder(c: Context): Boolean = sp(c).getBoolean("rowborder", false)
    fun setRowBorder(c: Context, v: Boolean) { sp(c).edit().putBoolean("rowborder", v).apply() }
    /** Quick Tips screen: true from the moment a code is activated until the tips have been shown once. */
    fun tipsPending(c: Context): Boolean = sp(c).getBoolean("tipspending", false)
    fun setTipsPending(c: Context, v: Boolean) { sp(c).edit().putBoolean("tipspending", v).apply() }
    /** How this portal + MAC wants VOD links requested ("rec" or "own"), learned from what played. */
    fun vodMode(c: Context): String = sp(c).getString("vodmode|" + who(c), "rec") ?: "rec"
    fun setVodMode(c: Context, v: String) { sp(c).edit().putString("vodmode|" + who(c), v).apply() }
    /** Movie screen style: 0 = grid (TiviMate style), 1 = poster rows (classic). */
    fun vodStyle(c: Context): Int = sp(c).getInt("vodstyle", 0)
    fun setVodStyle(c: Context, v: Int) { sp(c).edit().putInt("vodstyle", v).apply() }
    fun autostart(c: Context): Boolean = sp(c).getBoolean("autostart", true)
    fun setAutostart(c: Context, v: Boolean) { sp(c).edit().putBoolean("autostart", v).apply() }
    fun lastCh(c: Context): String = sp(c).getString("lastch", "") ?: ""
    fun setLastCh(c: Context, id: String) { sp(c).edit().putString("lastch", id).apply() }
    /** The channel last watched full screen (a preview alone never changes it): where Back from the main page returns to. */
    // Scoped per profile, same as favorites and last category: a channel ID from one portal has no meaning on another.
    fun fullCh(c: Context): String = sp(c).getString("fullch_" + Profiles.scope(c), "") ?: ""
    fun setFullCh(c: Context, id: String) { sp(c).edit().putString("fullch_" + Profiles.scope(c), id).apply() }
    // Scoped per profile, same as favorites: each portal/profile remembers its own last category
    // instead of sharing one key that only ever matches whichever portal saved it last.
    fun lastCat(c: Context): String = sp(c).getString("lastcat_" + Profiles.scope(c), "all") ?: "all"
    fun setLastCat(c: Context, id: String) { sp(c).edit().putString("lastcat_" + Profiles.scope(c), id).apply() }
    /** Opening a category goes back to the channel last on there (true, default) or to its first channel. */
    /** Full-screen 4K HDR: true = the TV switches to HDR for HDR channels; false (default) = shown in normal colours. */
    fun hdr(c: Context): Boolean = sp(c).getBoolean("hdr", false)
    fun setHdr(c: Context, v: Boolean) { sp(c).edit().putBoolean("hdr", v).apply() }
    /** Settings > System > Search History (On by default). */
    fun searchHist(c: Context): Boolean = sp(c).getBoolean("shist_on", true)
    fun setSearchHist(c: Context, v: Boolean) { sp(c).edit().putBoolean("shist_on", v).apply() }
    /** Recent searches for the current profile, newest first. kind: "all" = main Search screen, "vod" = movie & series search. */
    fun searches(c: Context, kind: String): List<String> = try {
        val a = org.json.JSONArray(sp(c).getString("shist_${kind}_" + Profiles.scope(c), "[]") ?: "[]")
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    } catch (e: Exception) { emptyList() }
    private fun putSearches(c: Context, kind: String, l: List<String>) {
        sp(c).edit().putString("shist_${kind}_" + Profiles.scope(c), org.json.JSONArray(l).toString()).apply()
    }
    /** Adds a search to the top (same words in any capitals only once), keeping the last 20. Nothing is saved when history is Off. */
    fun addSearch(c: Context, kind: String, q: String) {
        val t = q.trim()
        if (t.isEmpty() || !searchHist(c)) return
        putSearches(c, kind, (listOf(t) + searches(c, kind).filter { !it.equals(t, ignoreCase = true) }).take(20))
    }
    fun removeSearch(c: Context, kind: String, q: String) { putSearches(c, kind, searches(c, kind).filter { it != q }) }
    fun clearSearches(c: Context, kind: String) { sp(c).edit().remove("shist_${kind}_" + Profiles.scope(c)).apply() }
    /** When the portal in use was last found to have a frozen full guide (0 = not). Kept per portal and MAC. */
    fun epgStaleAt(c: Context): Long = if (sp(c).getString("epgstale_for", "") == who(c)) sp(c).getLong("epgstale_at", 0L) else 0L
    fun setEpgStaleAt(c: Context, t: Long) { sp(c).edit().putString("epgstale_for", who(c)).putLong("epgstale_at", t).apply() }
    /** Settings > Channels > Regional Guide Times (On by default). */
    fun guideShift(c: Context): Boolean = sp(c).getBoolean("gshift", true)
    fun setGuideShift(c: Context, v: Boolean) { sp(c).edit().putBoolean("gshift", v).apply() }
    fun catMemory(c: Context): Boolean = sp(c).getBoolean("catmem", true)
    fun setCatMemory(c: Context, v: Boolean) { sp(c).edit().putBoolean("catmem", v).apply() }
    /** Last channel on in each category: "category id" -> "channel id" (for the current profile). */
    fun catChannels(c: Context): MutableMap<String, String> {
        val out = HashMap<String, String>()
        try {
            val o = org.json.JSONObject(sp(c).getString("catch|" + who(c), "{}") ?: "{}")
            o.keys().forEach { out[it] = o.optString(it) }
        } catch (e: Exception) { }
        return out
    }
    fun setCatChannels(c: Context, m: Map<String, String>) {
        sp(c).edit().putString("catch|" + who(c), org.json.JSONObject(m as Map<*, *>).toString()).apply()
    }
    fun vsort(c: Context): Int = sp(c).getInt("vsort", 0)
    fun setVsort(c: Context, v: Int) { sp(c).edit().putInt("vsort", v).apply() }
    /** At start: false = open the last profile, true = ask "Who's watching?" (Settings > Profiles). */
    fun askProfile(c: Context): Boolean = sp(c).getBoolean("ask_profile", false)
    fun setAskProfile(c: Context, v: Boolean) { sp(c).edit().putBoolean("ask_profile", v).apply() }
    /** Live TV favorites of the profile in use. */
    fun favs(c: Context): Set<String> = sp(c).getStringSet("favs_" + Profiles.scope(c), emptySet()) ?: emptySet()
    fun toggleFav(c: Context, id: String): Boolean {
        val s = HashSet(favs(c))
        val added = if (s.contains(id)) { s.remove(id); false } else { s.add(id); true }
        sp(c).edit().putStringSet("favs_" + Profiles.scope(c), s).apply()
        return added
    }
}
