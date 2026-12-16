package com.livetvnow.player

import org.json.JSONArray
import org.json.JSONObject

/**
 * How episodes are named, ordered and turned into playable items. Used by the series screen, and by the player to
 * rebuild the season when an episode is started on its own (Continue Watching, history, search), so Previous /
 * Next Episode and auto-next work there too. Both build exactly the same items, so saved progress matches.
 */
object Episodes {

    /** seasonWord: name a nameless item "Season N" (series screen, season level) instead of "Episode N". */
    fun labelFor(o: JSONObject, idx: Int, seasonWord: Boolean): String {
        val n = o.optString("name")
        if (n.isNotBlank() && n != "null") return n
        val s = o.optString("series_name")
        if (s.isNotBlank() && s != "null") return s
        return (if (seasonWord) "Season " else "Episode ") + (idx + 1)
    }

    /**
     * Seasons 1 to last and episodes 1 to last, whatever order the portal sends (TIPTOP sends newest first).
     * Uses the portal's number fields, else the number in the name ("Season 10", "Episode 3"). Items with no number
     * keep their place after the numbered ones; if most items have no number, the portal's order is kept.
     */
    fun inOrder(l: List<JSONObject>): List<JSONObject> {
        fun num(o: JSONObject): Int? {
            for (k in listOf("season_number", "series_number", "episode_number", "episode_num", "number", "n")) {
                val v = o.optString(k).trim()
                if (v.isNotBlank() && v != "null" && v != "0") v.toIntOrNull()?.let { return it }
            }
            val name = listOf(o.optString("name"), o.optString("series_name")).firstOrNull { it.isNotBlank() && it != "null" } ?: return null
            Regex("(?i)(?:season|episode|ep|s|e)\\s*0*(\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
            return Regex("(\\d+)\\s*$").find(name.trim())?.groupValues?.get(1)?.toIntOrNull()
        }
        val nums = l.map { num(it) }
        if (nums.count { it != null } * 2 < l.size) return l
        return l.indices.sortedWith(compareBy({ nums[it] == null }, { nums[it] ?: 0 }, { it })).map { l[it] }
    }

    /** The classic list of episode numbers ("series": [1,2,3...]) as list items. */
    fun numberItems(arr: JSONArray): List<JSONObject> {
        val l = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) l.add(JSONObject().put("name", "Episode " + arr.optString(i)).put("n", arr.optString(i)))
        return l
    }

    /**
     * The playable item for one episode. oldStyle = the classic number list (all = that whole list, kept with the
     * episode so its neighbours can be found again later).
     */
    fun chFor(s: Channel, season: JSONObject?, o: JSONObject, pos: Int, oldStyle: Boolean, seasonWord: Boolean, all: List<JSONObject>): Channel {
        val label = s.name + "  -  " + labelFor(o, pos, seasonWord)
        if (oldStyle) {
            val n = o.optString("n")
            val r = JSONObject().put("sn", n).put("sid", s.id)
            // The episode list, kept short: "1-24" when the numbers run in order, otherwise the list itself.
            // Saved details are cut at 1500 characters, so a list that would not fit is left out (never cut).
            val nums = all.map { it.optString("n") }
            val ints = nums.map { it.toIntOrNull() }
            val run = ints.all { it != null } && ints.indices.all { i -> i == 0 || ints[i] == ints[i - 1]!! + 1 }
            if (run && nums.isNotEmpty()) r.put("eps", nums.first() + "-" + nums.last())
            else {
                val arr = JSONArray()
                for (x in nums) arr.put(x)
                if (arr.toString().length < 1000) r.put("eps", arr)
            }
            return Channel(s.id + ":" + n, 0, label, s.cmd, s.logo, "", 0, true, s.info, r.toString())
        }
        var num = ""
        for (k in listOf("series_number", "episode_number", "episode_num", "number", "episode")) {
            val v = o.optString(k)
            if (v.isNotBlank() && v != "null" && v != "0") { num = v; break }
        }
        if (num.isBlank()) num = Regex("(\\d+)\\s*$").find(labelFor(o, pos, seasonWord))?.groupValues?.get(1) ?: ""
        if (num.isBlank()) num = (pos + 1).toString()
        // Besides the episode's own code, keep the season's and the series' codes and the episode's position:
        // many portals (and apps like TiviMate) ask for "season or series code + episode number".
        val raw = JSONObject().put(
            "lk", "movie_id=${s.id}&season_id=${season?.optString("id") ?: "0"}&episode_id=${o.optString("id")}"
        ).put("sn", num)
            .put("secmd", season?.optString("cmd") ?: "")
            .put("scmd", s.cmd)
            .put("pos", (pos + 1).toString())
            .put("nm", labelFor(o, pos, seasonWord))
            .toString()
        return Channel(o.optString("id"), 0, label, o.optString("cmd"), s.logo, "", 0, true, s.info, raw)
    }

    private fun param(q: String, k: String): String =
        q.split("&").firstOrNull { it.startsWith("$k=") }?.substringAfter("=") ?: ""

    /** The series this episode belongs to ("" if unknown). */
    fun seriesIdOf(ch: Channel): String {
        val ro = try { JSONObject(ch.raw) } catch (e: Exception) { return "" }
        val lk = ro.optString("lk")
        if (lk.isNotBlank()) return param(lk, "movie_id")
        val sid = ro.optString("sid")
        if (sid.isNotBlank()) return sid
        return if (ch.id.contains(":")) ch.id.substringBefore(":") else ""
    }

    /**
     * The whole season around an episode started on its own, or null. Network for portal-listed seasons:
     * call off the main thread.
     */
    fun seasonOf(ch: Channel): List<Channel>? {
        val ro = try { JSONObject(ch.raw) } catch (e: Exception) { return null }
        val seriesName = ch.name.substringBeforeLast("  -  ", ch.name)
        var eps = ro.optJSONArray("eps")
        val range = ro.optString("eps")
        if (eps == null && range.contains("-")) {
            val a = range.substringBefore("-").toIntOrNull()
            val b = range.substringAfter("-").toIntOrNull()
            if (a != null && b != null && b >= a && b - a < 5000) { eps = JSONArray(); for (k in a..b) eps.put(k.toString()) }
        }
        if (eps != null && eps.length() > 1) {
            val sid = ro.optString("sid")
            if (sid.isBlank()) return null
            val s = Channel(sid, 0, seriesName, ch.cmd, ch.logo, "", 0, true, ch.info, "")
            val items = numberItems(eps)
            return items.mapIndexed { i, o -> chFor(s, null, o, i, true, false, items) }
        }
        val lk = ro.optString("lk")
        if (lk.isBlank()) return null
        val movie = param(lk, "movie_id")
        val seasonId = param(lk, "season_id").ifBlank { "0" }
        if (movie.isBlank()) return null
        val found = Store.api?.vodChildren("movie_id=$movie&season_id=$seasonId&episode_id=0") ?: return null
        if (found.size < 2) return null
        val s = Channel(movie, 0, seriesName, ro.optString("scmd"), ch.logo, "", 0, true, ch.info, "")
        val season = if (seasonId == "0") null else JSONObject().put("id", seasonId).put("cmd", ro.optString("secmd"))
        val items = inOrder(found)
        // Same naming as the series screen: episodes of a season, or a series listed without seasons.
        return items.mapIndexed { i, o -> chFor(s, season, o, i, false, season == null, items) }
    }
}
